@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.hossain.codematex.runtime

import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Message
import com.google.common.truth.Truth.assertThat
import dev.hossain.codematex.data.model.ChatMessage
import dev.hossain.codematex.data.model.ModelConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CancellationException

class LlmEngineImplTest {
    private lateinit var factory: FakeLlmEngineFactory
    private lateinit var engine: LlmEngineImpl

    @Before
    fun setUp() {
        factory = FakeLlmEngineFactory()
        engine = LlmEngineImpl(factory, UnconfinedTestDispatcher())
    }

    private fun runEngineTest(block: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) { block() }

    @Test
    fun `initialize skips loading for dev null model path`() =
        runEngineTest {
            engine.initialize(
                modelPath = DEV_STUB_MODEL_PATH,
                backend = LlmEngine.Backend.GPU,
            )

            assertThat(factory.createSessionRequests).isEmpty()
            assertThat(engine.getActiveBackend()).isNull()
        }

    @Test
    fun `initialize creates session through factory and tracks active backend`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )

            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
                systemInstruction = "You are a helpful assistant",
                config = ModelConfig(maxTokens = 128),
            )

            assertThat(factory.createSessionRequests).hasSize(1)
            with(factory.createSessionRequests.single()) {
                assertThat(modelPath).isEqualTo("/data/model.bin")
                assertThat(preferredBackend).isEqualTo(LlmEngine.Backend.GPU)
                assertThat(systemInstruction).isEqualTo("You are a helpful assistant")
                assertThat(config.maxTokens).isEqualTo(128)
            }
            assertThat(engine.getActiveBackend()).isEqualTo(LlmEngine.Backend.GPU)
        }

    @Test
    fun `initialize reuses in-memory engine when same model path is used`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )

            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
                systemInstruction = "First prompt",
                config = ModelConfig(maxTokens = 128),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
                systemInstruction = "Second prompt",
                config = ModelConfig(maxTokens = 256),
            )

            assertThat(factory.createSessionRequests).hasSize(1)
            assertThat(fakeEngine.createdConversations).hasSize(1)
            val systemContent =
                fakeEngine.createdConversations
                    .single()
                    .config
                    ?.systemInstruction
                    ?.contents
                    ?.first()
                    as? Content.Text
            assertThat(systemContent?.text).isEqualTo("Second prompt")
        }

    @Test
    fun `isModelLoaded returns true only when initialized with matching model path`() =
        runEngineTest {
            assertThat(engine.isModelLoaded("/data/model.bin")).isFalse()

            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )

            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            assertThat(engine.isModelLoaded("/data/model.bin")).isTrue()
            assertThat(engine.isModelLoaded("/data/other.bin")).isFalse()

            engine.cleanup()
            assertThat(engine.isModelLoaded("/data/model.bin")).isFalse()
        }

    @Test
    fun `initialize cleans up state when cancelled during session creation`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )

            val initJob =
                launch {
                    factory.onCreateSession = {
                        coroutineContext.job.cancel()
                    }
                    engine.initialize(
                        modelPath = "/data/model.bin",
                        backend = LlmEngine.Backend.GPU,
                    )
                }

            initJob.join()

            assertThat(initJob.isCancelled).isTrue()
            assertThat(engine.isInitialized()).isFalse()
            assertThat(engine.isModelLoaded("/data/model.bin")).isFalse()
        }

    @Test(expected = IllegalStateException::class)
    fun `runInference throws IllegalStateException when engine is not initialized`() =
        runEngineTest {
            engine.runInference("Hello") { _, _ -> }
        }

    @Test
    fun `runInference streams tokens from conversation`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val emittedTokens = mutableListOf<Pair<String, Boolean>>()
            val job =
                launch {
                    engine.runInference("Hello") { partial, done ->
                        emittedTokens.add(partial to done)
                    }
                }

            val message = fakeConversation.sentMessages.single()
            assertThat(message.input).isEqualTo("Hello")
            message.callback.onMessage(textMessage("Hello"))
            message.callback.onMessage(textMessage(" world"))
            message.callback.onDone()
            job.join()

            assertThat(emittedTokens)
                .containsExactly(
                    "Hello" to false,
                    " world" to false,
                    "" to true,
                ).inOrder()
        }

    @Test
    fun `runInference recreates CPU session and throws BackendFailureException on hardware failure`() =
        runEngineTest {
            val gpuEngine = FakeInferenceEngine()
            val gpuConversation = FakeInferenceConversation()
            val cpuEngine = FakeInferenceEngine()
            val cpuConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = gpuEngine,
                    conversation = gpuConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            factory.addSession(
                factory.createFakeSession(
                    engine = cpuEngine,
                    conversation = cpuConversation,
                    backend = LlmEngine.Backend.CPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val job =
                launch {
                    try {
                        engine.runInference("Hello") { _, _ -> }
                    } catch (e: BackendFailureException) {
                        assertThat(e.failedBackend).isEqualTo(LlmEngine.Backend.GPU)
                    }
                }

            val gpuMessage = gpuConversation.sentMessages.single()
            gpuMessage.callback.onError(
                com.google.ai.edge.litertlm
                    .LiteRtLmJniException("GPU failed"),
            )
            job.join()

            assertThat(factory.createSessionRequests).hasSize(2)
            assertThat(factory.createSessionRequests[1].preferredBackend).isEqualTo(LlmEngine.Backend.CPU)
            assertThat(gpuEngine.closed).isTrue()
            assertThat(gpuConversation.closed).isTrue()
            assertThat(engine.getActiveBackend()).isEqualTo(LlmEngine.Backend.CPU)

            // A second runInference call now uses the CPU session.
            val emittedTokens = mutableListOf<Pair<String, Boolean>>()
            val cpuJob =
                launch {
                    engine.runInference("Hello") { partial, done ->
                        emittedTokens.add(partial to done)
                    }
                }
            val cpuMessage = cpuConversation.sentMessages.single()
            cpuMessage.callback.onMessage(textMessage("OK"))
            cpuMessage.callback.onDone()
            cpuJob.join()

            assertThat(emittedTokens).containsExactly("OK" to false, "" to true).inOrder()
        }

    @Test
    fun `runInference recreates GPU session after NPU failure`() =
        runEngineTest {
            val npuEngine = FakeInferenceEngine()
            val npuConversation = FakeInferenceConversation()
            val gpuEngine = FakeInferenceEngine()
            val gpuConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = npuEngine,
                    conversation = npuConversation,
                    backend = LlmEngine.Backend.NPU,
                ),
            )
            factory.addSession(
                factory.createFakeSession(
                    engine = gpuEngine,
                    conversation = gpuConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.NPU,
            )

            val job =
                launch {
                    try {
                        engine.runInference("Hello") { _, _ -> }
                    } catch (e: BackendFailureException) {
                        assertThat(e.failedBackend).isEqualTo(LlmEngine.Backend.NPU)
                    }
                }

            npuConversation.sentMessages
                .single()
                .callback
                .onError(
                    com.google.ai.edge.litertlm
                        .LiteRtLmJniException("NPU failed"),
                )
            job.join()

            assertThat(factory.fallbackSessionRequests).containsExactly(LlmEngine.Backend.NPU)
            assertThat(factory.createSessionRequests[1].preferredBackend).isEqualTo(LlmEngine.Backend.GPU)
            assertThat(engine.getActiveBackend()).isEqualTo(LlmEngine.Backend.GPU)
            assertThat(npuEngine.closed).isTrue()
            assertThat(npuConversation.closed).isTrue()
        }

    @Test
    fun `runInference throws BackendFailureException and recreates CPU session on backend failure`() =
        runEngineTest {
            val gpuEngine = FakeInferenceEngine()
            val gpuConversation = FakeInferenceConversation()
            val cpuEngine = FakeInferenceEngine()
            val cpuConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = gpuEngine,
                    conversation = gpuConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            factory.addSession(
                factory.createFakeSession(
                    engine = cpuEngine,
                    conversation = cpuConversation,
                    backend = LlmEngine.Backend.CPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val job =
                launch {
                    try {
                        engine.runInference("Hello") { _, _ -> }
                    } catch (e: BackendFailureException) {
                        assertThat(e.failedBackend).isEqualTo(LlmEngine.Backend.GPU)
                    }
                }

            gpuConversation.sentMessages
                .single()
                .callback
                .onError(
                    com.google.ai.edge.litertlm
                        .LiteRtLmJniException("GPU failed"),
                )
            job.join()

            assertThat(gpuEngine.closed).isTrue()
            assertThat(gpuConversation.closed).isTrue()
            assertThat(engine.getActiveBackend()).isEqualTo(LlmEngine.Backend.CPU)
        }

    @Test
    fun `runInference does not retry when CPU backend fails`() =
        runEngineTest {
            val cpuEngine = FakeInferenceEngine()
            val cpuConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = cpuEngine,
                    conversation = cpuConversation,
                    backend = LlmEngine.Backend.CPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.CPU,
            )

            val job =
                launch {
                    try {
                        engine.runInference("Hello") { _, _ -> }
                    } catch (e: BackendFailureException) {
                        assertThat(e.failedBackend).isEqualTo(LlmEngine.Backend.CPU)
                    }
                }

            cpuConversation.sentMessages
                .single()
                .callback
                .onError(
                    com.google.ai.edge.litertlm
                        .LiteRtLmJniException("CPU failed"),
                )
            job.join()

            assertThat(factory.createSessionRequests).hasSize(1)
        }

    @Test
    fun `runInference does not fall back on non-backend errors`() =
        runEngineTest {
            val gpuEngine = FakeInferenceEngine()
            val gpuConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = gpuEngine,
                    conversation = gpuConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val job =
                launch {
                    try {
                        engine.runInference("Hello") { _, _ -> }
                    } catch (e: RuntimeException) {
                        assertThat(e.message).isEqualTo("Programming error")
                    }
                }

            gpuConversation.sentMessages
                .single()
                .callback
                .onError(RuntimeException("Programming error"))
            job.join()

            assertThat(factory.createSessionRequests).hasSize(1)
            assertThat(engine.getActiveBackend()).isEqualTo(LlmEngine.Backend.GPU)
        }

    @Test
    fun `runInference does not fall back to CPU when inference is cancelled`() =
        runEngineTest {
            val gpuEngine = FakeInferenceEngine()
            val gpuConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = gpuEngine,
                    conversation = gpuConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val emittedTokens = mutableListOf<Pair<String, Boolean>>()
            val job =
                launch {
                    engine.runInference("Hello") { partial, done ->
                        emittedTokens.add(partial to done)
                    }
                }

            val gpuMessage = gpuConversation.sentMessages.single()
            gpuMessage.callback.onMessage(textMessage("Hello"))
            gpuMessage.callback.onError(CancellationException("Task cancelled"))
            job.join()

            assertThat(factory.createSessionRequests).hasSize(1)
            assertThat(engine.getActiveBackend()).isEqualTo(LlmEngine.Backend.GPU)
            assertThat(emittedTokens).containsExactly("Hello" to false, "" to true).inOrder()
        }

    @Test
    fun `runInference rethrows when inference fails on CPU`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.CPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.CPU,
            )

            val error = RuntimeException("CPU failed")
            var caughtError: Throwable? = null
            val job =
                launch {
                    try {
                        engine.runInference("Hello") { _, _ -> }
                    } catch (e: Throwable) {
                        caughtError = e
                    }
                }

            fakeConversation.sentMessages
                .single()
                .callback
                .onError(error)
            job.join()

            assertThat(caughtError).isNotNull()
            assertThat(caughtError?.message).isEqualTo(error.message)
            assertThat(factory.createSessionRequests).hasSize(1)
        }

    @Test
    fun `stop cancels conversation`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            engine.stop()

            assertThat(fakeConversation.cancelled).isTrue()
        }

    @Test
    fun `resetConversation closes old conversation and creates new one`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            engine.resetConversation(
                systemInstruction = "New system prompt",
                config = ModelConfig(temperature = 0.5f, topK = 20, topP = 0.9f),
            )

            assertThat(fakeConversation.closed).isTrue()
            assertThat(fakeEngine.createdConversations).hasSize(1)
            val newConversation = fakeEngine.createdConversations.single()
            val newSystemContent =
                newConversation.config
                    ?.systemInstruction
                    ?.contents
                    ?.first()
                    as? Content.Text
            assertThat(newSystemContent?.text).isEqualTo("New system prompt")
            assertThat(newConversation.config?.samplerConfig?.temperature ?: 0.0).isWithin(0.001).of(0.5)
            assertThat(newConversation.config?.samplerConfig?.topK).isEqualTo(20)
            assertThat(newConversation.config?.samplerConfig?.topP ?: 0.0).isWithin(0.001).of(0.9)
        }

    @Test
    fun `resetConversation nulls conversation when recreation throws and avoids calling closed handle`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            // Simulate failure during conversation recreation
            fakeEngine.conversationToThrow = IllegalStateException("Native conversation allocation failed")

            val result =
                runCatching {
                    engine.resetConversation(
                        systemInstruction = "New prompt",
                        config = ModelConfig(),
                    )
                }

            assertThat(result.isFailure).isTrue()
            assertThat(result.exceptionOrNull()).hasMessageThat().isEqualTo("Native conversation allocation failed")
            // The old conversation was safely closed
            assertThat(fakeConversation.closed).isTrue()
            // No conversation is attached, so no token count may be reported for the closed one.
            assertThat(engine.currentTokenCount()).isNull()

            // Clear the fake's cancelled flag so the assertion below proves stop() does not call cancelProcess() when no live conversation exists.
            fakeConversation.cancelled = false
            engine.stop()
            assertThat(fakeConversation.cancelled).isFalse()

            // When running inference subsequently, the engine sees conversation is null and recreates it
            fakeEngine.conversationToThrow = null
            val job =
                launch {
                    engine.runInference("Hello after reset") { _, _ -> }
                }
            val recreatedConversation = fakeEngine.createdConversations.last()
            val recreatedMessage = recreatedConversation.sentMessages.single()
            recreatedMessage.callback.onDone()
            job.join()

            assertThat(recreatedConversation).isNotEqualTo(fakeConversation)
        }

    @Test
    fun `restoreHistory keeps the legacy prompt byte-identical when nothing is dropped`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(factory.createFakeSession(fakeEngine, fakeConversation, LlmEngine.Backend.CPU))
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.CPU,
                config = ModelConfig(maxTokens = 8192),
            )

            val messages = listOf(ChatMessage.User("Hello"), ChatMessage.Agent("Hi there"))
            lateinit var result: HistoryRestoreResult
            val job = launch { result = engine.restoreHistory(messages) }

            val expectedPrompt =
                "Here is the prior conversation context. Do not respond to this message, just acknowledge it internally:\n\n" +
                    "User: Hello\n\n" +
                    "Assistant: Hi there\n\n" +
                    "--- End of prior conversation ---"
            assertThat(fakeConversation.sentMessages.single().input).isEqualTo(expectedPrompt)
            fakeConversation.sentMessages
                .single()
                .callback
                .onDone()
            job.join()

            assertThat(result.droppedMessageCount).isEqualTo(0)
            assertThat(result.restoredMessageCount).isEqualTo(2)
        }

    @Test
    fun `restoreHistory drops old turns and stays under the context budget`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(factory.createFakeSession(fakeEngine, fakeConversation, LlmEngine.Backend.CPU))
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.CPU,
                config = ModelConfig(maxTokens = 1024),
            )

            val messages =
                (1..200).flatMap { index ->
                    listOf(
                        ChatMessage.User("question $index " + "x".repeat(120)),
                        ChatMessage.Agent("answer $index " + "y".repeat(120)),
                    )
                }
            lateinit var result: HistoryRestoreResult
            val job = launch { result = engine.restoreHistory(messages) }

            val sentPrompt = fakeConversation.sentMessages.single().input
            fakeConversation.sentMessages
                .single()
                .callback
                .onDone()
            job.join()

            // 60% of 1024 tokens is the ceiling for the whole seeded prompt.
            val promptTokens =
                dev.hossain.codematex.util.TokenEstimator
                    .estimateTokens(sentPrompt)
            assertThat(promptTokens).isAtMost((1024 * HistoryBudgeter.DEFAULT_BUDGET_RATIO).toInt())

            assertThat(result.droppedMessageCount).isGreaterThan(0)
            assertThat(result.restoredMessageCount).isLessThan(messages.size)
            assertThat(sentPrompt).contains("earlier messages omitted")
            assertThat(sentPrompt).contains("question 200")
            assertThat(sentPrompt).doesNotContain("question 1 ")
        }

    @Test
    fun `restoreHistory sends no prompt and reports everything dropped when the budget is unusable`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(factory.createFakeSession(fakeEngine, fakeConversation, LlmEngine.Backend.CPU))
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.CPU,
                config = ModelConfig(maxTokens = 1),
            )

            val result = engine.restoreHistory(listOf(ChatMessage.User("hello")))

            assertThat(result.restoredMessageCount).isEqualTo(0)
            assertThat(result.droppedMessageCount).isEqualTo(1)
            assertThat(fakeConversation.sentMessages).isEmpty()

            // The conversation stays usable for the next turn.
            val job = launch { engine.runInference("next") { _, _ -> } }
            assertThat(fakeConversation.sentMessages).hasSize(1)
            fakeConversation.sentMessages
                .single()
                .callback
                .onDone()
            job.join()
        }

    @Test
    fun `budgeted restore retries on the fallback backend with the omitted marker`() =
        runEngineTest {
            val gpuEngine = FakeInferenceEngine()
            val gpuConversation = FakeInferenceConversation()
            val cpuEngine = FakeInferenceEngine()
            val cpuConversation = FakeInferenceConversation()
            factory.addSession(factory.createFakeSession(gpuEngine, gpuConversation, LlmEngine.Backend.GPU))
            factory.addSession(factory.createFakeSession(cpuEngine, cpuConversation, LlmEngine.Backend.CPU))
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
                config = ModelConfig(maxTokens = 1024),
            )

            val messages =
                (1..120).flatMap { index ->
                    listOf(
                        ChatMessage.User("q$index " + "x".repeat(80)),
                        ChatMessage.Agent("a$index " + "y".repeat(80)),
                    )
                }
            lateinit var result: HistoryRestoreResult
            val job = launch { result = engine.restoreHistory(messages) }

            gpuConversation.sentMessages.single().callback.onError(
                com.google.ai.edge.litertlm
                    .LiteRtLmJniException("GPU failed"),
            )

            // The retry runs the same budgeted plan on the fallback session.
            val retriedMessage = cpuConversation.sentMessages.single()
            retriedMessage.callback.onDone()
            job.join()

            assertThat(engine.getActiveBackend()).isEqualTo(LlmEngine.Backend.CPU)
            val retriedPrompt = retriedMessage.input
            assertThat(retriedPrompt).contains("earlier messages omitted")
            assertThat(result.droppedMessageCount).isGreaterThan(0)
            val promptTokens =
                dev.hossain.codematex.util.TokenEstimator
                    .estimateTokens(retriedPrompt)
            assertThat(promptTokens).isAtMost((1024 * HistoryBudgeter.DEFAULT_BUDGET_RATIO).toInt())
        }

    @Test
    fun `restoreHistory seeds context through conversation`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val messages =
                listOf(
                    ChatMessage.User("Hello"),
                    ChatMessage.Agent("Hi there"),
                )
            val job =
                launch {
                    engine.restoreHistory(messages)
                }

            val message = fakeConversation.sentMessages.single()
            assertThat(message.input).contains("Hello")
            assertThat(message.input).contains("Hi there")
            message.callback.onDone()
            job.join()
        }

    @Test
    fun `restoreHistory preserves chronological order of alternating user and agent turns`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val messages =
                listOf(
                    ChatMessage.User("User1"),
                    ChatMessage.Agent("Agent1"),
                    ChatMessage.User("User2"),
                    ChatMessage.Agent("Agent2"),
                    ChatMessage.System("ignored"),
                    ChatMessage.Error("ignored"),
                )
            val job =
                launch {
                    engine.restoreHistory(messages)
                }

            val message = fakeConversation.sentMessages.single()
            val user1Index = message.input.indexOf("User: User1")
            val agent1Index = message.input.indexOf("Assistant: Agent1")
            val user2Index = message.input.indexOf("User: User2")
            val agent2Index = message.input.indexOf("Assistant: Agent2")

            assertThat(user1Index).isAtLeast(0)
            assertThat(agent1Index).isAtLeast(0)
            assertThat(user2Index).isAtLeast(0)
            assertThat(agent2Index).isAtLeast(0)
            assertThat(user1Index).isLessThan(agent1Index)
            assertThat(agent1Index).isLessThan(user2Index)
            assertThat(user2Index).isLessThan(agent2Index)
            assertThat(message.input).doesNotContain("System")
            assertThat(message.input).doesNotContain("Error")

            message.callback.onDone()
            job.join()
        }

    @Test
    fun `restoreHistory falls back to CPU when seeding fails on hardware backend`() =
        runEngineTest {
            val gpuEngine = FakeInferenceEngine()
            val gpuConversation = FakeInferenceConversation()
            val cpuEngine = FakeInferenceEngine()
            val cpuConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = gpuEngine,
                    conversation = gpuConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            factory.addSession(
                factory.createFakeSession(
                    engine = cpuEngine,
                    conversation = cpuConversation,
                    backend = LlmEngine.Backend.CPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val messages = listOf(ChatMessage.User("Hello"))
            val job =
                launch {
                    engine.restoreHistory(messages)
                }

            gpuConversation.sentMessages
                .single()
                .callback
                .onError(
                    com.google.ai.edge.litertlm
                        .LiteRtLmJniException("GPU failed"),
                )
            assertThat(cpuConversation.sentMessages).hasSize(1)
            cpuConversation.sentMessages
                .single()
                .callback
                .onDone()
            job.join()

            assertThat(factory.createSessionRequests).hasSize(2)
            assertThat(factory.createSessionRequests[1].preferredBackend).isEqualTo(LlmEngine.Backend.CPU)
            assertThat(gpuEngine.closed).isTrue()
            assertThat(gpuConversation.closed).isTrue()
        }

    @Test
    fun `restoreHistory cancellation cancels native processing without fallback`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.NPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.NPU,
            )

            val job =
                launch {
                    engine.restoreHistory(listOf(ChatMessage.User("Hello")))
                }

            val callback = fakeConversation.sentMessages.single().callback
            job.cancel()
            job.join()

            // Native code can still report a late terminal callback while unwinding.
            callback.onDone()

            assertThat(job.isCancelled).isTrue()
            assertThat(fakeConversation.cancelled).isTrue()
            assertThat(factory.fallbackSessionRequests).isEmpty()
            assertThat(factory.createSessionRequests).hasSize(1)
            assertThat(engine.getActiveBackend()).isEqualTo(LlmEngine.Backend.NPU)
        }

    @Test
    fun `restoreHistory propagates non-backend errors without fallback`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.NPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.NPU,
            )

            val expectedError = IllegalStateException("Conversation state is invalid")
            var caughtError: Throwable? = null
            val job =
                launch {
                    try {
                        engine.restoreHistory(listOf(ChatMessage.User("Hello")))
                    } catch (throwable: Throwable) {
                        caughtError = throwable
                    }
                }

            fakeConversation.sentMessages
                .single()
                .callback
                .onError(expectedError)
            job.join()

            assertThat(caughtError).isInstanceOf(IllegalStateException::class.java)
            assertThat(caughtError?.message).isEqualTo(expectedError.message)
            assertThat(factory.fallbackSessionRequests).isEmpty()
            assertThat(factory.createSessionRequests).hasSize(1)
            assertThat(engine.getActiveBackend()).isEqualTo(LlmEngine.Backend.NPU)
        }

    @Test
    fun `restoreHistory propagates CPU backend failure without retry`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.CPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.CPU,
            )

            var caughtError: Throwable? = null
            val job =
                launch {
                    try {
                        engine.restoreHistory(listOf(ChatMessage.User("Hello")))
                    } catch (throwable: Throwable) {
                        caughtError = throwable
                    }
                }

            fakeConversation.sentMessages
                .single()
                .callback
                .onError(
                    com.google.ai.edge.litertlm
                        .LiteRtLmJniException("CPU failed"),
                )
            job.join()

            assertThat(caughtError).isInstanceOf(BackendFailureException::class.java)
            assertThat((caughtError as BackendFailureException).failedBackend).isEqualTo(LlmEngine.Backend.CPU)
            assertThat(factory.fallbackSessionRequests).isEmpty()
            assertThat(factory.createSessionRequests).hasSize(1)
        }

    @Test
    fun `restoreHistory does nothing when engine is not initialized`() =
        runEngineTest {
            engine.restoreHistory(listOf(ChatMessage.User("Hello")))

            assertThat(factory.createSessionRequests).isEmpty()
        }

    @Test
    fun `cleanup closes engine and conversation`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            engine.cleanup()

            assertThat(fakeConversation.closed).isTrue()
            assertThat(fakeEngine.closed).isTrue()
            assertThat(engine.getActiveBackend()).isNull()
        }

    @Test
    fun `cleanup cancels in-flight inference before closing native handles`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            // Start an inference that stays in-flight: the fake conversation records the message but
            // never completes on its own, so runInference holds engineMutex, suspended.
            val inferenceJob =
                launch {
                    engine.runInference("Hello") { _, _ -> }
                }
            val message = fakeConversation.sentMessages.single()
            assertThat(fakeConversation.closed).isFalse()

            // Request cleanup concurrently while the inference still holds the lock.
            val cleanupJob = launch { engine.cleanup() }

            // cleanup() must first signal cancellation, and must NOT close the native handle while
            // the in-flight inference is still executing on it (that would be a use-after-free).
            assertThat(fakeConversation.cancelled).isTrue()
            assertThat(fakeConversation.closed).isFalse()

            // Simulate the native runtime delivering the terminal cancellation callback, which
            // unwinds the in-flight inference and releases engineMutex.
            message.callback.onError(CancellationException("Task cancelled"))
            inferenceJob.join()
            cleanupJob.join()

            // Only now, after the lock is free, may cleanup close the native handles.
            assertThat(fakeConversation.closed).isTrue()
            assertThat(fakeEngine.closed).isTrue()
            assertThat(engine.getActiveBackend()).isNull()
        }

    @Test
    fun `runInference ignores duplicate onDone callbacks`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val emittedTokens = mutableListOf<Pair<String, Boolean>>()
            val job =
                launch {
                    engine.runInference("Hello") { partial, done ->
                        emittedTokens.add(partial to done)
                    }
                }

            val message = fakeConversation.sentMessages.single()
            message.callback.onDone()
            message.callback.onDone()
            message.callback.onDone()
            job.join()

            assertThat(emittedTokens).containsExactly("" to true)
        }

    @Test
    fun `runInference completes when terminal consumer throws`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            var completed = false
            var terminalCalls = 0
            val job =
                launch {
                    engine.runInference("Hello") { _, done ->
                        if (done) {
                            terminalCalls++
                            throw AssertionError("Terminal consumer failed")
                        }
                    }
                    completed = true
                }

            fakeConversation.sentMessages
                .single()
                .callback
                .onDone()
            job.join()

            assertThat(completed).isTrue()
            assertThat(terminalCalls).isEqualTo(1)
        }

    @Test
    fun `runInference swallows onToken consumer throwable and still completes`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val emittedTokens = mutableListOf<Pair<String, Boolean>>()
            val job =
                launch {
                    engine.runInference("Hello") { partial, done ->
                        if (partial == "boom") throw AssertionError("Token consumer failed")
                        emittedTokens.add(partial to done)
                    }
                }

            val message = fakeConversation.sentMessages.single()
            message.callback.onMessage(textMessage("before"))
            message.callback.onMessage(textMessage("boom"))
            message.callback.onMessage(textMessage("after"))
            message.callback.onDone()
            job.join()

            assertThat(emittedTokens)
                .containsExactly(
                    "before" to false,
                    "after" to false,
                    "" to true,
                ).inOrder()
        }

    @Test
    fun `runInference is safe when cancellation races with late terminal callback`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val job =
                launch {
                    engine.runInference("Hello") { _, _ -> }
                }

            val message = fakeConversation.sentMessages.single()
            job.cancel()
            job.join()

            // After cancellation, a late native callback should not resume a completed continuation.
            message.callback.onDone()
            message.callback.onError(RuntimeException("Late error"))

            assertThat(fakeConversation.cancelled).isTrue()
        }

    @Test
    fun `runInference closes failed hardware session when CPU fallback creation fails`() =
        runEngineTest {
            val gpuEngine = FakeInferenceEngine()
            val gpuConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = gpuEngine,
                    conversation = gpuConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            // No CPU session configured, so fallback creation will throw.
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val job =
                launch {
                    try {
                        engine.runInference("Hello") { _, _ -> }
                    } catch (e: IllegalStateException) {
                        // Expected: CPU fallback factory has no session.
                    }
                }

            gpuConversation.sentMessages
                .single()
                .callback
                .onError(
                    com.google.ai.edge.litertlm
                        .LiteRtLmJniException("GPU failed"),
                )
            job.join()

            assertThat(gpuEngine.closed).isTrue()
            assertThat(gpuConversation.closed).isTrue()
            assertThat(engine.getActiveBackend()).isNull()
        }

    @Test
    fun `runInference closes failed GPU engine before creating CPU fallback session`() =
        runEngineTest {
            val gpuEngine = FakeInferenceEngine()
            val gpuConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = gpuEngine,
                    conversation = gpuConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            val cpuEngine = FakeInferenceEngine()
            val cpuConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = cpuEngine,
                    conversation = cpuConversation,
                    backend = LlmEngine.Backend.CPU,
                ),
            )

            var gpuClosedDuringFallbackCreation: Boolean? = null
            factory.onCreateSession = {
                // When fallback session creation starts, the old GPU engine/conversation must already be closed
                if (factory.fallbackSessionRequests.isNotEmpty()) {
                    gpuClosedDuringFallbackCreation = gpuEngine.closed && gpuConversation.closed
                }
            }

            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val job =
                launch {
                    try {
                        engine.runInference("Hello") { _, _ -> }
                    } catch (e: BackendFailureException) {
                        // Expected: hardware failure triggers fallback recreation and rethrows
                    }
                }

            gpuConversation.sentMessages
                .single()
                .callback
                .onError(
                    com.google.ai.edge.litertlm
                        .LiteRtLmJniException("GPU failed"),
                )
            job.join()

            assertThat(gpuClosedDuringFallbackCreation).isTrue()
            assertThat(gpuEngine.closed).isTrue()
            assertThat(gpuConversation.closed).isTrue()
            assertThat(engine.getActiveBackend()).isEqualTo(LlmEngine.Backend.CPU)
        }

    @Test
    fun `runInferenceIsolated uses a separate conversation from active chat`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val emittedTokens = mutableListOf<Pair<String, Boolean>>()
            val job =
                launch {
                    engine.runInferenceIsolated("Summary prompt") { partial, done ->
                        emittedTokens.add(partial to done)
                    }
                }

            // The active chat conversation should not receive the isolated prompt.
            assertThat(fakeConversation.sentMessages).isEmpty()

            // A new conversation should have been created from the same engine.
            assertThat(fakeEngine.createdConversations).hasSize(1)
            val isolatedConversation = fakeEngine.createdConversations.single()
            assertThat(isolatedConversation.sentMessages).hasSize(1)
            assertThat(isolatedConversation.sentMessages.single().input).isEqualTo("Summary prompt")

            isolatedConversation.sentMessages
                .single()
                .callback
                .onMessage(textMessage("Short"))
            isolatedConversation.sentMessages
                .single()
                .callback
                .onDone()
            job.join()

            assertThat(emittedTokens).containsExactly("Short" to false, "" to true).inOrder()
        }

    @Test
    fun `runInferenceIsolated closes isolated conversation on completion`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val job =
                launch {
                    engine.runInferenceIsolated("Summary prompt") { _, _ -> }
                }

            val isolatedConversation = fakeEngine.createdConversations.single()
            isolatedConversation.sentMessages
                .single()
                .callback
                .onDone()
            job.join()

            assertThat(isolatedConversation.closed).isTrue()
            assertThat(fakeConversation.closed).isFalse()
        }

    @Test
    fun `runInferenceIsolated closes isolated conversation on error`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val job =
                launch {
                    try {
                        engine.runInferenceIsolated("Summary prompt") { _, _ -> }
                    } catch (e: RuntimeException) {
                        // Expected.
                    }
                }

            val isolatedConversation = fakeEngine.createdConversations.single()
            isolatedConversation.sentMessages
                .single()
                .callback
                .onError(RuntimeException("Summary failed"))
            job.join()

            assertThat(isolatedConversation.closed).isTrue()
            assertThat(fakeConversation.closed).isFalse()
        }

    @Test
    fun `stop marks conversation cancelled and recreates conversation on next runInference`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            // User launches inference in-flight
            val inFlightJob =
                launch {
                    engine.runInference("In-flight prompt") { _, _ -> }
                }
            testScheduler.runCurrent()

            // User stops generation mid-flight
            engine.stop()
            inFlightJob.cancel()
            assertThat(fakeConversation.cancelled).isTrue()

            // Subsequent inference should create a fresh conversation from the loaded engine
            val emittedTokens = mutableListOf<String>()
            val job =
                launch {
                    engine.runInference("Follow-up prompt") { token, done ->
                        if (token.isNotEmpty()) emittedTokens.add(token)
                    }
                }

            // A new conversation should have been created from the loaded engine
            assertThat(fakeEngine.createdConversations).hasSize(1)
            val newConversation = fakeEngine.createdConversations.single()
            assertThat(newConversation.sentMessages).hasSize(1)
            assertThat(newConversation.sentMessages.single().input).isEqualTo("Follow-up prompt")

            newConversation.sentMessages
                .single()
                .callback
                .onMessage(textMessage("Response"))
            newConversation.sentMessages
                .single()
                .callback
                .onDone()
            job.join()

            assertThat(emittedTokens).containsExactly("Response")
            assertThat(fakeConversation.closed).isTrue()
        }

    @Test
    fun `stop sets needsHistoryRestoration and restoreHistory clears it on recreated conversation`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            assertThat(engine.needsHistoryRestoration()).isFalse()

            // User launches inference in-flight
            val inFlightJob =
                launch {
                    engine.runInference("In-flight prompt") { _, _ -> }
                }
            testScheduler.runCurrent()

            // User stops generation mid-flight
            engine.stop()
            inFlightJob.cancel()
            assertThat(fakeConversation.cancelled).isTrue()
            assertThat(engine.needsHistoryRestoration()).isTrue()

            // Calling restoreHistory recreates conversation and restores history
            val restoreJob =
                launch {
                    engine.restoreHistory(listOf(ChatMessage.User("Prior turn")))
                }
            testScheduler.runCurrent()
            val newConversation = fakeEngine.createdConversations.single()
            newConversation.sentMessages
                .single()
                .callback
                .onDone()
            restoreJob.join()

            assertThat(engine.needsHistoryRestoration()).isFalse()
            assertThat(newConversation.sentMessages.single().input).contains("Prior turn")
        }

    @Test
    fun `stop when idle does not mark conversation cancelled or need restoration`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            // When idle, stop cancels native process safely but does not mark conversation cancelled
            engine.stop()
            assertThat(fakeConversation.cancelled).isTrue()
            assertThat(engine.needsHistoryRestoration()).isFalse()
        }

    @Test
    fun `cancelled inference callback recreates conversation on next runInference`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation,
                    backend = LlmEngine.Backend.GPU,
                ),
            )
            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
            )

            val job1 =
                launch {
                    engine.runInference("First prompt") { _, _ -> }
                }

            fakeConversation.sentMessages.single().callback.onError(
                CancellationException("Task cancelled"),
            )
            job1.join()

            // Subsequent inference should create a fresh conversation
            val emittedTokens = mutableListOf<String>()
            val job2 =
                launch {
                    engine.runInference("Second prompt") { token, done ->
                        if (token.isNotEmpty()) emittedTokens.add(token)
                    }
                }

            assertThat(fakeEngine.createdConversations).hasSize(1)
            val newConversation = fakeEngine.createdConversations.single()
            assertThat(newConversation.sentMessages.single().input).isEqualTo("Second prompt")

            newConversation.sentMessages
                .single()
                .callback
                .onMessage(textMessage("Success"))
            newConversation.sentMessages
                .single()
                .callback
                .onDone()
            job2.join()

            assertThat(emittedTokens).containsExactly("Success")
            assertThat(fakeConversation.closed).isTrue()
        }

    @Test
    fun `initialize switches model and cleans up previous engine when new model path is provided`() =
        runEngineTest {
            val engine1 = FakeInferenceEngine()
            val conv1 = FakeInferenceConversation()
            val engine2 = FakeInferenceEngine()
            val conv2 = FakeInferenceConversation()

            factory.addSession(
                factory.createFakeSession(
                    engine = engine1,
                    conversation = conv1,
                    backend = LlmEngine.Backend.CPU,
                ),
            )
            factory.addSession(
                factory.createFakeSession(
                    engine = engine2,
                    conversation = conv2,
                    backend = LlmEngine.Backend.CPU,
                ),
            )

            engine.initialize(modelPath = "/models/model1.bin", backend = LlmEngine.Backend.CPU)
            assertThat(engine.isModelLoaded("/models/model1.bin")).isTrue()

            engine.initialize(modelPath = "/models/model2.bin", backend = LlmEngine.Backend.CPU)
            assertThat(engine1.closed).isTrue()
            assertThat(conv1.closed).isTrue()
            assertThat(engine.isModelLoaded("/models/model2.bin")).isTrue()
        }

    @Test
    fun `restoreHistory recreates conversation when previously cancelled`() =
        runEngineTest {
            val fakeConversation1 = FakeInferenceConversation()
            val fakeConversation2 = FakeInferenceConversation()
            val fakeEngine = FakeInferenceEngine()

            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation1,
                    backend = LlmEngine.Backend.CPU,
                ),
            )
            factory.addSession(
                factory.createFakeSession(
                    engine = fakeEngine,
                    conversation = fakeConversation2,
                    backend = LlmEngine.Backend.CPU,
                ),
            )

            engine.initialize(modelPath = "/models/model.bin", backend = LlmEngine.Backend.CPU)

            val job1 =
                launch {
                    engine.runInference("prompt") { _, _ -> }
                }
            testScheduler.runCurrent()
            job1.cancel()
            testScheduler.runCurrent()

            val restoreJob =
                launch {
                    engine.restoreHistory(listOf(ChatMessage.User("User message")))
                }
            testScheduler.runCurrent()
            val newConversation = fakeEngine.createdConversations.last()
            newConversation.sentMessages
                .single()
                .callback
                .onDone()
            restoreJob.join()

            assertThat(fakeConversation1.closed).isTrue()
            assertThat(newConversation.sentMessages).hasSize(1)
        }

    @Test
    fun `initialize waits for in-flight cleanup before creating a fresh session`() =
        runTest {
            val testFactory = FakeLlmEngineFactory()
            val testEngine = LlmEngineImpl(testFactory, StandardTestDispatcher(testScheduler))

            val engineA = FakeInferenceEngine()
            val conversationA = FakeInferenceConversation()
            val engineB = FakeInferenceEngine()
            val conversationB = FakeInferenceConversation()
            testFactory.addSession(
                testFactory.createFakeSession(engineA, conversationA, LlmEngine.Backend.GPU),
            )
            testFactory.addSession(
                testFactory.createFakeSession(engineB, conversationB, LlmEngine.Backend.CPU),
            )

            testEngine.initialize(modelPath = "/models/a.litertlm", backend = LlmEngine.Backend.GPU)

            // Hold engineMutex with an in-flight inference so cleanup cannot finish.
            val inferenceJob =
                launch {
                    testEngine.runInference("hello") { _, _ -> }
                }
            runCurrent()

            val cleanupJob = launch { testEngine.cleanup() }
            runCurrent()

            // A new initialization arrives while cleanup is still waiting for the mutex.
            val initJob =
                launch {
                    testEngine.initialize(modelPath = "/models/b.litertlm", backend = LlmEngine.Backend.CPU)
                }
            runCurrent()

            assertThat(engineA.closed).isFalse()
            assertThat(conversationA.cancelled).isTrue()

            conversationA.sentMessages
                .single()
                .callback
                .onDone()
            advanceUntilIdle()

            inferenceJob.join()
            cleanupJob.join()
            initJob.join()

            // Cleanup ran to completion before re-initialization, so no state was reused from
            // the closed engine and the new session was created from scratch.
            assertThat(engineA.closed).isTrue()
            assertThat(conversationA.closed).isTrue()
            assertThat(testFactory.createSessionRequests).hasSize(2)
            assertThat(testEngine.isModelLoaded("/models/b.litertlm")).isTrue()
            assertThat(testEngine.getActiveBackend()).isEqualTo(LlmEngine.Backend.CPU)
        }

    @Test
    fun `cancelled initialization does not overwrite a newer session`() =
        runTest {
            val testFactory = FakeLlmEngineFactory()
            val testEngine = LlmEngineImpl(testFactory, StandardTestDispatcher(testScheduler))

            val engineA = FakeInferenceEngine()
            val conversationA = FakeInferenceConversation()
            val engineB = FakeInferenceEngine()
            val conversationB = FakeInferenceConversation()
            testFactory.addSession(
                testFactory.createFakeSession(engineA, conversationA, LlmEngine.Backend.GPU),
            )
            testFactory.addSession(
                testFactory.createFakeSession(engineB, conversationB, LlmEngine.Backend.CPU),
            )

            val releaseA = CompletableDeferred<Unit>()
            testFactory.afterCreateSession = { session ->
                if (session.engine === engineA) releaseA.await()
            }

            // Chat A starts initializing and stalls after the session was created.
            val jobA =
                launch {
                    testEngine.initialize(modelPath = "/models/a.litertlm", backend = LlmEngine.Backend.GPU)
                }
            runCurrent()

            // User navigates away mid-init, then opens chat B.
            jobA.cancel()
            testFactory.afterCreateSession = null
            val jobB =
                launch {
                    testEngine.initialize(modelPath = "/models/b.litertlm", backend = LlmEngine.Backend.CPU)
                }
            releaseA.complete(Unit)
            advanceUntilIdle()

            jobB.join()

            // A's cancelled init released its native handles and never became the active session.
            assertThat(engineA.closed).isTrue()
            assertThat(conversationA.closed).isTrue()
            assertThat(testEngine.isModelLoaded("/models/b.litertlm")).isTrue()
            assertThat(testEngine.getActiveBackend()).isEqualTo(LlmEngine.Backend.CPU)
            assertThat(conversationB.sentMessages).isEmpty()
        }

    @Test
    fun `switching model resets the chat conversation and applies the new sampler config`() =
        runEngineTest {
            val engine1 = FakeInferenceEngine()
            val conv1 = FakeInferenceConversation()
            val engine2 = FakeInferenceEngine()
            val conv2 = FakeInferenceConversation()
            factory.addSession(factory.createFakeSession(engine1, conv1, LlmEngine.Backend.GPU))
            factory.addSession(factory.createFakeSession(engine2, conv2, LlmEngine.Backend.CPU))

            engine.initialize(
                modelPath = "/models/model1.bin",
                backend = LlmEngine.Backend.GPU,
                systemInstruction = "prompt one",
                config = ModelConfig(maxTokens = 128, temperature = 0.2f, topK = 10, topP = 0.5f),
            )

            engine.initialize(
                modelPath = "/models/model2.bin",
                backend = LlmEngine.Backend.CPU,
                systemInstruction = "prompt two",
                config = ModelConfig(maxTokens = 512, temperature = 0.9f, topK = 40, topP = 0.95f),
            )

            // Old conversation and engine are released, and the new model was initialized with the new sampler config.
            assertThat(conv1.closed).isTrue()
            assertThat(engine1.closed).isTrue()
            val newModelRequest = factory.createSessionRequests.last()
            assertThat(newModelRequest.modelPath).isEqualTo("/models/model2.bin")
            assertThat(newModelRequest.config.temperature).isEqualTo(0.9f)
            assertThat(newModelRequest.config.topK).isEqualTo(40)

            // The very next turn goes to the new conversation, not the old chat session.
            val inferenceJob =
                launch {
                    engine.runInference("second question") { _, _ -> }
                }
            conv2.sentMessages
                .single()
                .callback
                .onDone()
            inferenceJob.join()
            assertThat(conv1.sentMessages).isEmpty()
            assertThat(conv2.sentMessages.single().input).isEqualTo("second question")
        }

    @Test
    fun `currentTokenCount is null before initialization`() =
        runEngineTest {
            assertThat(engine.currentTokenCount()).isNull()
            assertThat(engine.maxContextTokens()).isNull()
        }

    @Test
    fun `currentTokenCount returns live native count and maxContextTokens reports configured limit`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation().apply { tokenCountValue = 137 }
            factory.addSession(factory.createFakeSession(fakeEngine, fakeConversation, LlmEngine.Backend.CPU))

            engine.initialize(
                modelPath = "/models/model.bin",
                backend = LlmEngine.Backend.CPU,
                config = ModelConfig(maxTokens = 4096),
            )

            assertThat(engine.maxContextTokens()).isEqualTo(4096)
            assertThat(engine.currentTokenCount()).isEqualTo(137)
        }

    @Test
    fun `currentTokenCount updates after a completed turn`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(factory.createFakeSession(fakeEngine, fakeConversation, LlmEngine.Backend.CPU))
            engine.initialize(modelPath = "/models/model.bin", backend = LlmEngine.Backend.CPU)

            val inferenceJob =
                launch {
                    engine.runInference("hello") { _, _ -> }
                }
            fakeConversation.tokenCountValue = 256
            fakeConversation.sentMessages
                .single()
                .callback
                .onDone()
            inferenceJob.join()

            assertThat(engine.currentTokenCount()).isEqualTo(256)
        }

    @Test
    fun `currentTokenCount returns null when native count is unavailable`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation().apply { tokenCountValue = -1 }
            factory.addSession(factory.createFakeSession(fakeEngine, fakeConversation, LlmEngine.Backend.CPU))
            engine.initialize(modelPath = "/models/model.bin", backend = LlmEngine.Backend.CPU)

            assertThat(engine.currentTokenCount()).isNull()
        }

    @Test
    fun `currentTokenCount returns null instead of crashing when native call throws`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation =
                FakeInferenceConversation().apply { tokenCountToThrow = IllegalStateException("jni failure") }
            factory.addSession(factory.createFakeSession(fakeEngine, fakeConversation, LlmEngine.Backend.CPU))
            engine.initialize(modelPath = "/models/model.bin", backend = LlmEngine.Backend.CPU)

            assertThat(engine.currentTokenCount()).isNull()
        }

    @Test
    fun `currentTokenCount serves the last known value while inference holds the engine lock`() =
        runTest {
            val testFactory = FakeLlmEngineFactory()
            val testEngine = LlmEngineImpl(testFactory, StandardTestDispatcher(testScheduler))
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation().apply { tokenCountValue = 42 }
            testFactory.addSession(testFactory.createFakeSession(fakeEngine, fakeConversation, LlmEngine.Backend.CPU))
            testEngine.initialize(modelPath = "/models/model.bin", backend = LlmEngine.Backend.CPU)

            assertThat(testEngine.currentTokenCount()).isEqualTo(42)

            // A streaming turn holds engineMutex, so the reader must fall back without blocking.
            fakeConversation.tokenCountValue = 999
            val inferenceJob = launch { testEngine.runInference("hello") { _, _ -> } }
            runCurrent()

            assertThat(testEngine.currentTokenCount()).isEqualTo(42)

            fakeConversation.sentMessages
                .single()
                .callback
                .onDone()
            advanceUntilIdle()
            inferenceJob.join()

            assertThat(testEngine.currentTokenCount()).isEqualTo(999)
        }

    @Test
    fun `resetConversation and cleanup reset the reported token counts`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation().apply { tokenCountValue = 512 }
            factory.addSession(factory.createFakeSession(fakeEngine, fakeConversation, LlmEngine.Backend.CPU))
            engine.initialize(
                modelPath = "/models/model.bin",
                backend = LlmEngine.Backend.CPU,
                config = ModelConfig(maxTokens = 2048),
            )
            assertThat(engine.currentTokenCount()).isEqualTo(512)

            engine.resetConversation(config = ModelConfig(maxTokens = 2048))
            assertThat(engine.currentTokenCount()).isEqualTo(0)
            assertThat(engine.maxContextTokens()).isEqualTo(2048)

            engine.cleanup()
            assertThat(engine.currentTokenCount()).isNull()
            assertThat(engine.maxContextTokens()).isNull()
        }

    @Test
    fun `transient token count failure preserves the last known value`() =
        runTest {
            val testFactory = FakeLlmEngineFactory()
            val testEngine = LlmEngineImpl(testFactory, StandardTestDispatcher(testScheduler))
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation().apply { tokenCountValue = 200 }
            testFactory.addSession(testFactory.createFakeSession(fakeEngine, fakeConversation, LlmEngine.Backend.CPU))
            testEngine.initialize(modelPath = "/models/model.bin", backend = LlmEngine.Backend.CPU)

            // First turn succeeds and caches 200.
            val firstTurn = launch { testEngine.runInference("one") { _, _ -> } }
            runCurrent()
            fakeConversation.sentMessages
                .single()
                .callback
                .onDone()
            advanceUntilIdle()
            firstTurn.join()
            assertThat(testEngine.currentTokenCount()).isEqualTo(200)

            // Second turn fails to read the native count; the cached value must survive.
            fakeConversation.tokenCountToThrow = IllegalStateException("jni failure")
            val secondTurn = launch { testEngine.runInference("two") { _, _ -> } }
            runCurrent()
            assertThat(testEngine.currentTokenCount()).isEqualTo(200)

            fakeConversation.sentMessages
                .last()
                .callback
                .onDone()
            advanceUntilIdle()
            secondTurn.join()
            assertThat(testEngine.currentTokenCount()).isEqualTo(200)
        }

    @Test
    fun `restoreHistory refreshes the token count from the seeded conversation`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(factory.createFakeSession(fakeEngine, fakeConversation, LlmEngine.Backend.CPU))
            engine.initialize(modelPath = "/models/model.bin", backend = LlmEngine.Backend.CPU)

            val restoreJob =
                launch {
                    engine.restoreHistory(
                        listOf(ChatMessage.User("hi")),
                    )
                }
            fakeConversation.tokenCountValue = 96
            fakeConversation.sentMessages
                .single()
                .callback
                .onDone()
            restoreJob.join()

            assertThat(engine.currentTokenCount()).isEqualTo(96)
        }

    @Test
    fun `failed initialization leaves no reported context limit`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            factory.addSession(factory.createFakeSession(fakeEngine, FakeInferenceConversation(), LlmEngine.Backend.CPU))
            factory.onCreateSession = { throw IllegalStateException("engine creation failed") }

            val failure =
                runCatching {
                    engine.initialize(
                        modelPath = "/models/model.bin",
                        backend = LlmEngine.Backend.CPU,
                        config = ModelConfig(maxTokens = 4096),
                    )
                }

            assertThat(failure.isFailure).isTrue()
            assertThat(engine.maxContextTokens()).isNull()
            assertThat(engine.currentTokenCount()).isNull()
        }

    @Test
    fun `engine reuse keeps the original native context limit`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation()
            factory.addSession(factory.createFakeSession(fakeEngine, fakeConversation, LlmEngine.Backend.CPU))

            engine.initialize(
                modelPath = "/models/model.bin",
                backend = LlmEngine.Backend.CPU,
                config = ModelConfig(maxTokens = 128),
            )
            // Reusing the native engine does not resize its context window.
            engine.initialize(
                modelPath = "/models/model.bin",
                backend = LlmEngine.Backend.CPU,
                config = ModelConfig(maxTokens = 256),
            )

            assertThat(engine.maxContextTokens()).isEqualTo(128)
        }

    @Test
    fun `fallback engine reports the configured context limit`() =
        runEngineTest {
            val gpuEngine = FakeInferenceEngine()
            val gpuConversation = FakeInferenceConversation()
            val cpuEngine = FakeInferenceEngine()
            val cpuConversation = FakeInferenceConversation()
            factory.addSession(factory.createFakeSession(gpuEngine, gpuConversation, LlmEngine.Backend.GPU))
            factory.addSession(factory.createFakeSession(cpuEngine, cpuConversation, LlmEngine.Backend.CPU))

            engine.initialize(
                modelPath = "/data/model.bin",
                backend = LlmEngine.Backend.GPU,
                config = ModelConfig(maxTokens = 2048),
            )
            engine.resetConversation(config = ModelConfig(maxTokens = 4096))
            // resetConversation replaces the conversation; drive the newly active one.
            val activeConversation = gpuEngine.createdConversations.last()

            val job =
                launch {
                    try {
                        engine.runInference("Hello") { _, _ -> }
                    } catch (_: BackendFailureException) {
                        // Expected: the failed GPU session is replaced by a CPU session.
                    }
                }
            activeConversation.sentMessages.single().callback.onError(
                com.google.ai.edge.litertlm
                    .LiteRtLmJniException("GPU failed"),
            )
            job.join()

            assertThat(engine.getActiveBackend()).isEqualTo(LlmEngine.Backend.CPU)
            assertThat(engine.maxContextTokens()).isEqualTo(4096)
        }

    @Test
    fun `cancelled conversation serves cached count instead of reading native state`() =
        runEngineTest {
            val fakeEngine = FakeInferenceEngine()
            val fakeConversation = FakeInferenceConversation().apply { tokenCountValue = 64 }
            factory.addSession(factory.createFakeSession(fakeEngine, fakeConversation, LlmEngine.Backend.CPU))
            engine.initialize(modelPath = "/models/model.bin", backend = LlmEngine.Backend.CPU)
            assertThat(engine.currentTokenCount()).isEqualTo(64)

            // Cancel an in-flight turn. The native side may still be unwinding, so the next read
            // must serve the cache instead of touching the conversation.
            val job = launch { engine.runInference("question") { _, _ -> } }
            job.cancel()
            job.join()
            assertThat(engine.needsHistoryRestoration()).isTrue()

            fakeConversation.tokenCountToThrow = IllegalStateException("still streaming")
            assertThat(engine.currentTokenCount()).isEqualTo(64)
        }

    @Test
    fun `failed fallback clears the previous token count`() =
        runEngineTest {
            val gpuEngine = FakeInferenceEngine()
            val gpuConversation = FakeInferenceConversation().apply { tokenCountValue = 300 }
            factory.addSession(factory.createFakeSession(gpuEngine, gpuConversation, LlmEngine.Backend.GPU))
            engine.initialize(modelPath = "/data/model.bin", backend = LlmEngine.Backend.GPU)
            assertThat(engine.currentTokenCount()).isEqualTo(300)

            // The fallback request fails, so no session is attached afterwards.
            factory.onFallbackSession = { throw IllegalStateException("fallback failed") }
            val job =
                launch {
                    try {
                        engine.runInference("Hello") { _, _ -> }
                    } catch (_: Throwable) {
                        // Expected failure path under test.
                    }
                }
            gpuConversation.sentMessages.single().callback.onError(
                com.google.ai.edge.litertlm
                    .LiteRtLmJniException("GPU failed"),
            )
            job.join()

            assertThat(engine.currentTokenCount()).isNull()
            assertThat(engine.maxContextTokens()).isNull()
        }

    private fun textMessage(text: String): Message {
        val content =
            Content
                .Text(text)
        val contents =
            Contents
                .of(content)
        return Message
            .model(contents)
    }
}
