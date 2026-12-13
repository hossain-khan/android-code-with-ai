@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.hossain.codematex.ui.screens.chat

import com.google.common.truth.Truth.assertThat
import com.slack.circuit.retained.LocalRetainedStateRegistry
import com.slack.circuit.retained.RetainedStateRegistry
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.test.FakeNavigator
import com.slack.circuit.test.test
import dev.hossain.codematex.data.ChatInferenceEvent
import dev.hossain.codematex.data.ChatInferenceOrchestrator
import dev.hossain.codematex.data.ContextWindowUsage
import dev.hossain.codematex.data.FakeChatInferenceOrchestrator
import dev.hossain.codematex.data.FakeTopicPromptProvider
import dev.hossain.codematex.data.TopicPromptProvider
import dev.hossain.codematex.data.model.ChatMessage
import dev.hossain.codematex.data.model.CodingTopic
import dev.hossain.codematex.data.model.DownloadStatus
import dev.hossain.codematex.data.model.ModelConfig
import dev.hossain.codematex.data.model.TutorPersona
import dev.hossain.codematex.data.repository.ChatSessionRepository
import dev.hossain.codematex.data.repository.FakeChatSessionRepository
import dev.hossain.codematex.data.repository.FakeModelConfigStore
import dev.hossain.codematex.data.repository.FakeModelRepository
import dev.hossain.codematex.data.repository.FakeUserPreferencesStore
import dev.hossain.codematex.data.repository.ModelConfigStore
import dev.hossain.codematex.data.repository.ModelRepository
import dev.hossain.codematex.data.repository.UserPreferencesStore
import dev.hossain.codematex.data.repository.testModel
import dev.hossain.codematex.domain.compaction.CompactionOutcome
import dev.hossain.codematex.domain.compaction.SummarizationContextCompactor
import dev.hossain.codematex.ui.screens.aimodels.ModelPickerScreen
import dev.hossain.codematex.ui.screens.lessons.ChapterScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException

/**
 * Unit tests for [ChatPresenter].
 */
class ChatPresenterTest {
    private val configStore: ModelConfigStore = FakeModelConfigStore()
    private val fakeSessionRepo = FakeChatSessionRepository()
    private val fakeChatInferenceOrchestrator = FakeChatInferenceOrchestrator()
    private val fakeUserPreferencesStore = FakeUserPreferencesStore()
    private val fakeTopicPromptProvider = FakeTopicPromptProvider()

    private fun createPresenter(
        navigator: Navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN)),
        screen: ChatScreen = ChatScreen(CodingTopic.KOTLIN),
        modelRepository: ModelRepository,
        sessionRepository: ChatSessionRepository = fakeSessionRepo,
        configStore: ModelConfigStore = this.configStore,
        userPreferencesStore: UserPreferencesStore = fakeUserPreferencesStore,
        chatInferenceOrchestrator: ChatInferenceOrchestrator = fakeChatInferenceOrchestrator,
        topicPromptProvider: TopicPromptProvider = fakeTopicPromptProvider,
    ): ChatPresenter =
        ChatPresenter(
            navigator = navigator,
            screen = screen,
            modelRepository = modelRepository,
            sessionRepository = sessionRepository,
            configStore = configStore,
            userPreferencesStore = userPreferencesStore,
            chatInferenceOrchestrator = chatInferenceOrchestrator,
            topicPromptProvider = topicPromptProvider,
        )

    @Test
    fun `given no downloaded models - emits no model selected with false`() =
        runTest {
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(testModel(downloadStatus = DownloadStatus.NOT_DOWNLOADED)),
                    selectedModel = null,
                )
            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                )

            presenter.test {
                val state = expectMostRecentItem() as ChatScreen.State.NoModelSelected
                assertThat(state.hasDownloadedModels).isFalse()
                assertThat(state.topic).isEqualTo(CodingTopic.KOTLIN)
            }
        }

    @Test
    fun `given models downloaded - emits no model selected with true`() =
        runTest {
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(testModel(downloadStatus = DownloadStatus.DOWNLOADED)),
                    selectedModel = null,
                )
            val navigator = FakeNavigator(ChatScreen(CodingTopic.ANDROID))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.ANDROID),
                    modelRepository = fakeModelRepo,
                )

            presenter.test {
                val state = expectMostRecentItem() as ChatScreen.State.NoModelSelected
                assertThat(state.hasDownloadedModels).isTrue()
                assertThat(state.topic).isEqualTo(CodingTopic.ANDROID)
            }
        }

    @Test
    fun `given open model picker event - navigates to model picker screen`() =
        runTest {
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = emptyList(),
                    selectedModel = null,
                )
            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                )

            presenter.test {
                val state = expectMostRecentItem() as ChatScreen.State.NoModelSelected
                state.eventSink(ChatScreen.Event.OpenModelPicker)
                assertThat(navigator.awaitNextScreen()).isEqualTo(ModelPickerScreen)
            }
        }

    @Test
    fun `given model is selected - emits active state with model details and default persona`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                )

            presenter.test {
                val state = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(state.isPreparing).isFalse()
                assertThat(state.isGenerating).isFalse()
                assertThat(state.topic).isEqualTo(CodingTopic.KOTLIN)
                assertThat(state.persona).isEqualTo(TutorPersona.SENIOR_ENGINEER)
            }
        }

    @Test
    fun `given stored persona in user preferences - initializes active state with stored persona`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val customPreferencesStore = FakeUserPreferencesStore(initialSelectedPersona = TutorPersona.INTERVIEW_COACH)
            val navigator = FakeNavigator(ChatScreen(CodingTopic.PYTHON))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.PYTHON),
                    modelRepository = fakeModelRepo,
                    userPreferencesStore = customPreferencesStore,
                )

            presenter.test {
                val state = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(state.topic).isEqualTo(CodingTopic.PYTHON)
                assertThat(state.persona).isEqualTo(TutorPersona.INTERVIEW_COACH)
            }
        }

    @Test
    fun `given select persona event - updates active persona, resets engine, and persists to user preferences`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val preferencesStore = FakeUserPreferencesStore(initialSelectedPersona = TutorPersona.SENIOR_ENGINEER)
            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    userPreferencesStore = preferencesStore,
                )

            presenter.test {
                val state = expectMostRecentItem() as ChatScreen.State.Active
                state.eventSink(ChatScreen.Event.SelectPersona(TutorPersona.BEGINNER_FRIENDLY))

                val updatedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(updatedState.persona).isEqualTo(TutorPersona.BEGINNER_FRIENDLY)
                assertThat(preferencesStore.getSelectedPersona()).isEqualTo(TutorPersona.BEGINNER_FRIENDLY)
                assertThat(fakeChatInferenceOrchestrator.resetConversationPersonas).contains(TutorPersona.BEGINNER_FRIENDLY)
            }
        }

    @Test
    fun `given resumed session - reset clears messages and sessionId and next message creates new session`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val resumedSessionId = "resumed-session-123"
            val existingMessages = listOf(ChatMessage.User("Prior question"), ChatMessage.Agent("Prior answer"))
            val sessionRepo = FakeChatSessionRepository(messages = existingMessages)

            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            fakeOrchestrator.initializeResult = Result.success(existingMessages)
            fakeOrchestrator.messageEvents = listOf(ChatInferenceEvent.Token("Fresh answer"), ChatInferenceEvent.Done)

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN, sessionId = resumedSessionId))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN, sessionId = resumedSessionId),
                    modelRepository = fakeModelRepo,
                    sessionRepository = sessionRepo,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val initialState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(initialState.messages).hasSize(2)

                // Reset session
                initialState.eventSink(ChatScreen.Event.ResetSession)
                val resetState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(resetState.messages).isEmpty()

                // Next message should create a new conversation (passing sessionId = null to saveSession)
                resetState.eventSink(ChatScreen.Event.SendMessage("New turn"))
                expectMostRecentItem() // generation & save completes

                val lastSaved = sessionRepo.savedSessions.lastOrNull()
                assertThat(lastSaved).isNotNull()
                assertThat(lastSaved?.third).isNull()
            }
        }

    @Test
    fun `given new chat session - re-initialization passes assigned sessionId and conversation messages`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val sessionRepo = FakeChatSessionRepository()
            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            fakeOrchestrator.messageEvents = listOf(ChatInferenceEvent.Token("Bot answer"), ChatInferenceEvent.Done)

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    sessionRepository = sessionRepo,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val initialState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(fakeOrchestrator.initializeCalls).hasSize(1)
                val initialInitCall = fakeOrchestrator.initializeCalls.first()
                assertThat(initialInitCall.sessionId).isNull()
                assertThat(initialInitCall.existingMessages).isEmpty()

                initialState.eventSink(ChatScreen.Event.SendMessage("User question"))
                val activeState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(activeState.isGenerating).isFalse()
                assertThat(activeState.messages).hasSize(2)

                // Trigger re-initialization (e.g. rotation, retry)
                activeState.eventSink(ChatScreen.Event.Retry)
                expectMostRecentItem()

                assertThat(fakeOrchestrator.initializeCalls).hasSize(2)
                val reInitCall = fakeOrchestrator.initializeCalls.last()
                assertThat(reInitCall.sessionId).isNotNull()
                assertThat(reInitCall.existingMessages).hasSize(2)
            }
        }

    @Test
    fun `given resumed session with model already loaded - sets isRestoringHistory true while initializing and false after`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val sessionRepo = FakeChatSessionRepository(messages = listOf(ChatMessage.User("Prior question")))
            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            fakeOrchestrator.isModelLoadedValue = true
            val initDeferred = CompletableDeferred<Unit>()
            fakeOrchestrator.onInitialize = {
                initDeferred.await()
            }

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN, sessionId = "session-123"))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN, sessionId = "session-123"),
                    modelRepository = fakeModelRepo,
                    sessionRepository = sessionRepo,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                // While initialization is running (suspended on initDeferred)
                val preparingState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(preparingState.isPreparing).isTrue()
                assertThat(preparingState.isRestoringHistory).isTrue()

                // Allow initialization to complete
                initDeferred.complete(Unit)

                val completedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(completedState.isPreparing).isFalse()
                assertThat(completedState.isRestoringHistory).isFalse()
            }
        }

    @Test
    fun `given new chat session with model not loaded - keeps isRestoringHistory false while initializing`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            fakeOrchestrator.isModelLoadedValue = false
            val initDeferred = CompletableDeferred<Unit>()
            fakeOrchestrator.onInitialize = {
                initDeferred.await()
            }

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                // While initialization is running (cold engine load)
                val preparingState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(preparingState.isPreparing).isTrue()
                assertThat(preparingState.isRestoringHistory).isFalse()

                initDeferred.complete(Unit)

                val completedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(completedState.isPreparing).isFalse()
                assertThat(completedState.isRestoringHistory).isFalse()
            }
        }

    @Test
    fun `given persona switch with existing messages - calls switchPersona with history and updates persona`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val existingMessages = listOf(ChatMessage.User("Existing question"), ChatMessage.Agent("Existing answer"))
            val sessionRepo = FakeChatSessionRepository(messages = existingMessages)

            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            fakeOrchestrator.initializeResult = Result.success(existingMessages)

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    sessionRepository = sessionRepo,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val initialState = expectMostRecentItem() as ChatScreen.State.Active
                initialState.eventSink(ChatScreen.Event.SelectPersona(TutorPersona.INTERVIEW_COACH))

                val updatedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(updatedState.persona).isEqualTo(TutorPersona.INTERVIEW_COACH)

                val switchCall = fakeOrchestrator.switchPersonaCalls.lastOrNull()
                assertThat(switchCall).isNotNull()
                assertThat(switchCall?.persona).isEqualTo(TutorPersona.INTERVIEW_COACH)
                assertThat(switchCall?.messages?.any { it is ChatMessage.System }).isTrue()
            }
        }

    @Test
    fun `given persistence failure after inference done - preserves assistant response and exposes saveErrorMessage`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val sessionRepo = FakeChatSessionRepository()
            sessionRepo.saveException = IOException("Disk full")

            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            fakeOrchestrator.messageEvents = listOf(ChatInferenceEvent.Token("Generated code answer"), ChatInferenceEvent.Done)

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    sessionRepository = sessionRepo,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val initialState = expectMostRecentItem() as ChatScreen.State.Active
                initialState.eventSink(ChatScreen.Event.SendMessage("Write quicksort"))

                val postDoneState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(postDoneState.isGenerating).isFalse()
                assertThat(postDoneState.saveErrorMessage).isEqualTo("Disk full")

                // Verify the generated assistant response was NOT deleted or replaced with an Error message
                val lastMessage = postDoneState.messages.lastOrNull()
                assertThat(lastMessage).isInstanceOf(ChatMessage.Agent::class.java)
                assertThat((lastMessage as ChatMessage.Agent).content).isEqualTo("Generated code answer")
                assertThat(lastMessage.isStreaming).isFalse()
            }
        }

    @Test
    fun `given save error - retry save persists conversation and clears error`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val sessionRepo = FakeChatSessionRepository()
            sessionRepo.saveException = IOException("Temporary DB lock")

            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            fakeOrchestrator.messageEvents = listOf(ChatInferenceEvent.Token("Response"), ChatInferenceEvent.Done)

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    sessionRepository = sessionRepo,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val initialState = expectMostRecentItem() as ChatScreen.State.Active
                initialState.eventSink(ChatScreen.Event.SendMessage("Hello"))

                val failedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(failedState.saveErrorMessage).isEqualTo("Temporary DB lock")

                // Database lock clears
                sessionRepo.saveException = null

                failedState.eventSink(ChatScreen.Event.RetrySave)
                val recoveredState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(recoveredState.saveErrorMessage).isNull()
                assertThat(sessionRepo.savedSessions).hasSize(1)
            }
        }

    @Test
    fun `given active generation - stop generation transitions streaming message to terminal state`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            fakeOrchestrator.messageEvents = listOf(ChatInferenceEvent.Token("Partial output"))

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val initialState = expectMostRecentItem() as ChatScreen.State.Active
                initialState.eventSink(ChatScreen.Event.SendMessage("Long question"))

                val streamingState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(streamingState.isGenerating).isTrue()

                streamingState.eventSink(ChatScreen.Event.StopGeneration)
                val stoppedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(stoppedState.isGenerating).isFalse()
                val lastMessage = stoppedState.messages.lastOrNull() as? ChatMessage.Agent
                assertThat(lastMessage).isNotNull()
                assertThat(lastMessage?.isStreaming).isFalse()
                assertThat(fakeOrchestrator.stopCalls).isEqualTo(1)
            }
        }

    @Test
    fun `given SelectPersona event - updates persona, persists to store, and orchestrates persona switch`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            val userPrefsStore = FakeUserPreferencesStore(initialSelectedPersona = TutorPersona.SENIOR_ENGINEER)

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    userPreferencesStore = userPrefsStore,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val initialState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(initialState.persona).isEqualTo(TutorPersona.SENIOR_ENGINEER)

                initialState.eventSink(ChatScreen.Event.SelectPersona(TutorPersona.INTERVIEW_COACH))

                val updatedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(updatedState.persona).isEqualTo(TutorPersona.INTERVIEW_COACH)
                assertThat(userPrefsStore.getSelectedPersona()).isEqualTo(TutorPersona.INTERVIEW_COACH)
            }
        }

    @Test
    fun `given model config update in store - configInfo is dynamically updated in active state`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val localConfigStore = FakeModelConfigStore()

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    configStore = localConfigStore,
                )

            presenter.test {
                val initialState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(initialState.configInfo).isEqualTo("Temp: 0.7, Top-K: 40, Top-P: 1.0")
                val initialCalls = fakeChatInferenceOrchestrator.initializeCalls.size

                localConfigStore.setConfig(model.id, ModelConfig(temperature = 0.2f, topK = 10, topP = 0.8f, maxTokens = 512))

                val updatedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(updatedState.configInfo).isEqualTo("Temp: 0.2, Top-K: 10, Top-P: 0.8")
                assertThat(fakeChatInferenceOrchestrator.initializeCalls.size).isEqualTo(initialCalls + 1)
            }
        }

    @Test
    fun `given active model with context window - emits contextStats with calculated used tokens`() =
        runTest {
            val model =
                testModel(
                    id = "litert-community/gemma-4-E2B-it-litert-lm",
                    downloadStatus = DownloadStatus.DOWNLOADED,
                ).copy(contextWindow = 8192)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val presenter =
                createPresenter(
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                )

            presenter.test {
                val state = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(state.contextStats).isNotNull()
                assertThat(state.contextStats?.maxTokens).isEqualTo(8192)
                assertThat(state.contextStats?.usedTokens ?: 0).isGreaterThan(0)
            }
        }

    @Test
    fun `given native context usage - context bar uses engine limit and real token count`() =
        runTest {
            val model =
                testModel(
                    id = "litert-community/gemma-4-E2B-it-litert-lm",
                    downloadStatus = DownloadStatus.DOWNLOADED,
                ).copy(contextWindow = 8192)
            val fakeModelRepo = FakeModelRepository(availableModels = listOf(model), selectedModel = model)
            fakeChatInferenceOrchestrator.contextWindowUsageValue =
                ContextWindowUsage(usedTokens = 1000, maxTokens = 4096)
            val presenter =
                createPresenter(
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                )

            presenter.test {
                val state = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(state.contextStats?.usedTokens).isEqualTo(1000)
                // Denominator follows the engine's configured maxNumTokens, not the catalog window.
                assertThat(state.contextStats?.maxTokens).isEqualTo(4096)
                assertThat(state.contextStats?.isEstimated).isFalse()
            }
        }

    @Test
    fun `context usage event after a turn updates the bar with the native snapshot`() =
        runTest {
            val model =
                testModel(
                    id = "litert-community/gemma-4-E2B-it-litert-lm",
                    downloadStatus = DownloadStatus.DOWNLOADED,
                ).copy(contextWindow = 8192)
            val fakeModelRepo = FakeModelRepository(availableModels = listOf(model), selectedModel = model)
            fakeChatInferenceOrchestrator.contextWindowUsageValue =
                ContextWindowUsage(usedTokens = null, maxTokens = 2048)
            fakeChatInferenceOrchestrator.messageEvents =
                listOf(
                    ChatInferenceEvent.Token("answer"),
                    ChatInferenceEvent.Done,
                    ChatInferenceEvent.ContextUsageUpdated(
                        ContextWindowUsage(usedTokens = 2048, maxTokens = 2048),
                    ),
                )
            val presenter =
                createPresenter(
                    screen = ChatScreen(CodingTopic.KOTLIN, saveToHistory = false),
                    modelRepository = fakeModelRepo,
                )

            presenter.test {
                val active = expectMostRecentItem() as ChatScreen.State.Active
                active.eventSink(ChatScreen.Event.SendMessage("Explain this"))

                val completed = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(completed.contextStats?.usedTokens).isEqualTo(2048)
                assertThat(completed.contextStats?.maxTokens).isEqualTo(2048)
                assertThat(completed.contextStats?.isCritical).isTrue()
            }
        }

    @Test
    fun `given no native context usage - context bar falls back to an estimate`() =
        runTest {
            val model =
                testModel(
                    id = "litert-community/gemma-4-E2B-it-litert-lm",
                    downloadStatus = DownloadStatus.DOWNLOADED,
                ).copy(contextWindow = 8192)
            val fakeModelRepo = FakeModelRepository(availableModels = listOf(model), selectedModel = model)
            fakeChatInferenceOrchestrator.contextWindowUsageValue = null
            val presenter =
                createPresenter(
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                )

            presenter.test {
                val state = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(state.contextStats?.isEstimated).isTrue()
                assertThat(state.contextStats?.maxTokens).isEqualTo(8192)
                assertThat(state.contextStats?.usedTokens ?: 0).isGreaterThan(0)
            }
        }

    @Test
    fun `context usage drops after resetting the session`() =
        runTest {
            val model =
                testModel(
                    id = "litert-community/gemma-4-E2B-it-litert-lm",
                    downloadStatus = DownloadStatus.DOWNLOADED,
                ).copy(contextWindow = 8192)
            val fakeModelRepo = FakeModelRepository(availableModels = listOf(model), selectedModel = model)
            fakeChatInferenceOrchestrator.contextWindowUsageValue =
                ContextWindowUsage(usedTokens = 900, maxTokens = 1024)
            val presenter =
                createPresenter(
                    screen = ChatScreen(CodingTopic.KOTLIN, saveToHistory = false),
                    modelRepository = fakeModelRepo,
                )

            presenter.test {
                val active = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(active.contextStats?.usedTokens).isEqualTo(900)

                fakeChatInferenceOrchestrator.contextWindowUsageValue =
                    ContextWindowUsage(usedTokens = 0, maxTokens = 1024)
                active.eventSink(ChatScreen.Event.ResetSession)
                advanceUntilIdle()

                val reset = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(reset.contextStats?.usedTokens).isEqualTo(0)
                assertThat(reset.contextStats?.maxTokens).isEqualTo(1024)
            }
        }

    @Test
    fun `given ephemeral session with saveToHistory false - does not save conversation to session repository`() =
        runTest {
            val model = testModel(downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val fakeSessionRepo = FakeChatSessionRepository()
            fakeChatInferenceOrchestrator.messageEvents =
                listOf(
                    ChatInferenceEvent.Token("Lesson response"),
                    ChatInferenceEvent.Done,
                )
            val presenter =
                createPresenter(
                    screen = ChatScreen(CodingTopic.KOTLIN, saveToHistory = false),
                    modelRepository = fakeModelRepo,
                    sessionRepository = fakeSessionRepo,
                )

            presenter.test {
                val active = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(active.saveToHistory).isFalse()
                active.eventSink(ChatScreen.Event.SendMessage("Explain this lesson"))

                // Wait for generation to complete
                val completedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(completedState.messages).isNotEmpty()
                assertThat(fakeSessionRepo.savedSessions).isEmpty()
            }
        }

    @Test
    fun `given screen with initialPrompt - automatically triggers send message`() =
        runTest {
            val model = testModel(downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val fakeSessionRepo = FakeChatSessionRepository()
            fakeChatInferenceOrchestrator.messageEvents =
                listOf(
                    ChatInferenceEvent.Token("Auto-response"),
                    ChatInferenceEvent.Done,
                )
            val presenter =
                createPresenter(
                    screen = ChatScreen(CodingTopic.KOTLIN, saveToHistory = false, initialPrompt = "Initial question"),
                    modelRepository = fakeModelRepo,
                    sessionRepository = fakeSessionRepo,
                )

            presenter.test {
                // Should auto-send and produce messages
                val finalState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(finalState.messages.any { it is ChatMessage.User && it.content == "Initial question" }).isTrue()
            }
        }

    @Test
    fun `given OpenCourse event - navigates to chapter screen`() =
        runTest {
            val model = testModel(downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                )

            presenter.test {
                val state = expectMostRecentItem() as ChatScreen.State.Active
                state.eventSink(ChatScreen.Event.OpenCourse("kotlin-foundations"))
                assertThat(navigator.awaitNextScreen()).isEqualTo(ChapterScreen("kotlin-foundations"))
            }
        }

    @Test
    fun `given inference cancelled - resets isGenerating and allows subsequent message sending`() =
        runTest {
            val model = testModel(downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            fakeOrchestrator.messageFlow =
                flow {
                    emit(ChatInferenceEvent.Token("Partial output before cancel"))
                    throw CancellationException("Simulated coroutine scope cancellation")
                }

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val initialState = expectMostRecentItem() as ChatScreen.State.Active
                initialState.eventSink(ChatScreen.Event.SendMessage("First question"))

                // Cancellation resets isGenerating and clears isStreaming on the last agent bubble
                val cancelledState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(cancelledState.isGenerating).isFalse()
                val lastMessage = cancelledState.messages.lastOrNull() as? ChatMessage.Agent
                assertThat(lastMessage).isNotNull()
                assertThat(lastMessage?.isStreaming).isFalse()
                assertThat(lastMessage?.content).isEqualTo("Partial output before cancel")
                assertThat(fakeOrchestrator.stopCalls).isAtLeast(1)

                // Subsequent message sending must NOT be blocked
                fakeOrchestrator.messageFlow = null
                fakeOrchestrator.messageEvents =
                    listOf(
                        ChatInferenceEvent.Token("Subsequent answer"),
                        ChatInferenceEvent.Done,
                    )

                cancelledState.eventSink(ChatScreen.Event.SendMessage("Second question"))

                val completedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(completedState.isGenerating).isFalse()
                val subsequentAgent = completedState.messages.lastOrNull() as? ChatMessage.Agent
                assertThat(subsequentAgent).isNotNull()
                assertThat(subsequentAgent?.isStreaming).isFalse()
                assertThat(subsequentAgent?.content).isEqualTo("Subsequent answer")
            }
        }

    @Test
    fun `given inference native error or Throwable - resets isGenerating, stops engine, and allows recovery`() =
        runTest {
            val model = testModel(downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            fakeOrchestrator.messageFlow =
                flow {
                    emit(ChatInferenceEvent.Token("Partial token"))
                    throw RuntimeException("Simulated native JNI crash")
                }

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val initialState = expectMostRecentItem() as ChatScreen.State.Active
                initialState.eventSink(ChatScreen.Event.SendMessage("Trigger crash"))

                val errorState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(errorState.isGenerating).isFalse()
                val lastError = errorState.messages.lastOrNull() as? ChatMessage.Error
                assertThat(lastError).isNotNull()
                assertThat(lastError?.message).isEqualTo("Simulated native JNI crash")
                assertThat(fakeOrchestrator.stopCalls).isAtLeast(1)

                // Subsequent message sending must succeed after error
                fakeOrchestrator.messageFlow = null
                fakeOrchestrator.messageEvents =
                    listOf(
                        ChatInferenceEvent.Token("Recovered answer"),
                        ChatInferenceEvent.Done,
                    )

                errorState.eventSink(ChatScreen.Event.SendMessage("Recovered question"))

                val recoveredState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(recoveredState.isGenerating).isFalse()
                val recoveredAgent = recoveredState.messages.lastOrNull() as? ChatMessage.Agent
                assertThat(recoveredAgent).isNotNull()
                assertThat(recoveredAgent?.content).isEqualTo("Recovered answer")
            }
        }

    @Test
    fun `given retained messages with stale streaming state - sanitizes streaming flag on composition`() =
        runTest {
            val model = testModel(downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val fakeSessionRepo =
                FakeChatSessionRepository(
                    messages =
                        listOf(
                            ChatMessage.User("User question"),
                            ChatMessage.Agent(content = "Interrupted response", isStreaming = true),
                        ),
                )

            val presenter =
                createPresenter(
                    screen = ChatScreen(CodingTopic.KOTLIN, sessionId = "session-123"),
                    modelRepository = fakeModelRepo,
                    sessionRepository = fakeSessionRepo,
                )

            presenter.test {
                val state = expectMostRecentItem() as ChatScreen.State.Active
                val lastMessage = state.messages.lastOrNull() as? ChatMessage.Agent
                assertThat(lastMessage).isNotNull()
                assertThat(lastMessage?.isStreaming).isFalse()
                assertThat(lastMessage?.content).isEqualTo("Interrupted response")
            }
        }

    @Test
    fun `given in-flight inference - back event cancels inference and stops orchestrator`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val hangSignal = CompletableDeferred<Unit>()
            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            fakeOrchestrator.messageFlow =
                flow {
                    emit(ChatInferenceEvent.Token("First chunk"))
                    hangSignal.await()
                    emit(ChatInferenceEvent.Done)
                }

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val state = expectMostRecentItem() as ChatScreen.State.Active
                state.eventSink(ChatScreen.Event.SendMessage("Hello world"))

                val streamingState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(streamingState.isGenerating).isTrue()

                // Trigger Back event while generating
                streamingState.eventSink(ChatScreen.Event.Back)

                // Should have stopped orchestrator and popped navigation
                assertThat(fakeOrchestrator.stopCalls).isAtLeast(1)
                navigator.awaitPop()

                val stoppedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(stoppedState.isGenerating).isFalse()

                // Release hangSignal
                hangSignal.complete(Unit)
            }
        }

    @Test
    fun `given in-flight inference - retained across recreation and completes in recreated composition`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val resumeSignal = CompletableDeferred<Unit>()
            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            fakeOrchestrator.messageFlow =
                flow {
                    emit(ChatInferenceEvent.Token("Part 1"))
                    resumeSignal.await()
                    emit(ChatInferenceEvent.Token(" Part 2"))
                    emit(ChatInferenceEvent.Done)
                }

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            val registry = RetainedStateRegistry()

            // First composition: send message and stream first chunk
            presenter.test(LocalRetainedStateRegistry provides registry) {
                val state = expectMostRecentItem() as ChatScreen.State.Active
                state.eventSink(ChatScreen.Event.SendMessage("Explain suspend functions"))

                val streamingState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(streamingState.isGenerating).isTrue()
                val agentMsg = streamingState.messages.last() as ChatMessage.Agent
                assertThat(agentMsg.content).isEqualTo("Part 1")
                assertThat(agentMsg.isStreaming).isTrue()

                // Save retained state to simulate configuration change / recreation
                registry.saveAll()
                cancelAndIgnoreRemainingEvents()
            }

            // Verify initialize was called once
            val initialCallCount = fakeOrchestrator.initializeCalls.size

            // Second composition: recreated presenter with preserved retained registry
            presenter.test(LocalRetainedStateRegistry provides registry) {
                val recreatedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(recreatedState.isGenerating).isTrue()
                assertThat(recreatedState.messages).isNotEmpty()

                // Resume in-flight stream
                resumeSignal.complete(Unit)

                // The in-flight stream finishes and emits final completed message
                val completedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(completedState.isGenerating).isFalse()
                val finalAgentMsg = completedState.messages.last() as ChatMessage.Agent
                assertThat(finalAgentMsg.content).isEqualTo("Part 1 Part 2")
                assertThat(finalAgentMsg.isStreaming).isFalse()

                // Verify no second initialization or stop occurred
                assertThat(fakeOrchestrator.initializeCalls.size).isEqualTo(initialCallCount)
                assertThat(fakeOrchestrator.stopCalls).isEqualTo(0)
            }
        }

    @Test
    fun `given in-flight inference - stopping inference does not trigger second initialize call when model is still loaded`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val hangSignal = CompletableDeferred<Unit>()
            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            fakeOrchestrator.messageFlow =
                flow {
                    emit(ChatInferenceEvent.Token("Generating..."))
                    hangSignal.await()
                }

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val state = expectMostRecentItem() as ChatScreen.State.Active
                val initCountBeforeSend = fakeOrchestrator.initializeCalls.size

                state.eventSink(ChatScreen.Event.SendMessage("Hello world"))
                val streamingState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(streamingState.isGenerating).isTrue()

                // Trigger Stop
                streamingState.eventSink(ChatScreen.Event.StopGeneration)
                val stoppedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(stoppedState.isGenerating).isFalse()

                // Verify initialize was NOT called again on Stop
                assertThat(fakeOrchestrator.initializeCalls.size).isEqualTo(initCountBeforeSend)
                hangSignal.complete(Unit)
            }
        }

    @Test
    fun `given in-flight inference - stopping inference with pending config change triggers re-initialization after stop`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val hangSignal = CompletableDeferred<Unit>()
            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            fakeOrchestrator.messageFlow =
                flow {
                    emit(ChatInferenceEvent.Token("Generating..."))
                    hangSignal.await()
                }

            val fakeConfigStore = FakeModelConfigStore()

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    configStore = fakeConfigStore,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val state = expectMostRecentItem() as ChatScreen.State.Active
                val initCountAtStart = fakeOrchestrator.initializeCalls.size

                state.eventSink(ChatScreen.Event.SendMessage("Hello world"))
                val streamingState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(streamingState.isGenerating).isTrue()

                // Change config while generating
                fakeConfigStore.setConfig(model.id, ModelConfig(temperature = 0.9f, topK = 50, topP = 0.95f))
                assertThat(fakeOrchestrator.initializeCalls.size).isEqualTo(initCountAtStart)

                // Trigger Stop
                streamingState.eventSink(ChatScreen.Event.StopGeneration)
                val stoppedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(stoppedState.isGenerating).isFalse()

                // Verify initialize was invoked after stop to apply pending config change
                assertThat(fakeOrchestrator.initializeCalls.size).isEqualTo(initCountAtStart + 1)
                hangSignal.complete(Unit)
            }
        }

    @Test
    fun `given in-flight inference - config update mid-stream does not re-initialize or clear streaming message during generation`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val hangSignal = CompletableDeferred<Unit>()
            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            fakeOrchestrator.messageFlow =
                flow {
                    emit(ChatInferenceEvent.Token("Thinking..."))
                    hangSignal.await()
                    emit(ChatInferenceEvent.Done)
                }

            val fakeConfigStore = FakeModelConfigStore()

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    configStore = fakeConfigStore,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val state = expectMostRecentItem() as ChatScreen.State.Active
                val initCountAtStart = fakeOrchestrator.initializeCalls.size

                state.eventSink(ChatScreen.Event.SendMessage("Hello world"))
                val streamingState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(streamingState.isGenerating).isTrue()

                // Update config while generation is in flight
                fakeConfigStore.setConfig(model.id, ModelConfig(temperature = 0.9f, topK = 50, topP = 0.95f))

                // Verify initialize was NOT invoked mid-flight and streaming message is intact
                assertThat(fakeOrchestrator.initializeCalls.size).isEqualTo(initCountAtStart)
                val lastMsg = (expectMostRecentItem() as ChatScreen.State.Active).messages.last() as ChatMessage.Agent
                assertThat(lastMsg.content).isEqualTo("Thinking...")
                assertThat(lastMsg.isStreaming).isTrue()

                // Complete generation
                hangSignal.complete(Unit)

                // Once generation finishes, presenter detects config mismatch and applies pending reinit
                val finalState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(finalState.isGenerating).isFalse()
                assertThat(fakeOrchestrator.initializeCalls.size).isEqualTo(initCountAtStart + 1)
            }
        }

    @Test
    fun `given idle chat with leftover streaming agent message on cold launch - defensive cleanup marks it not streaming`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val staleStreamingMsg = ChatMessage.Agent(content = "Interrupted response", isStreaming = true)
            val sessionRepo = FakeChatSessionRepository(messages = listOf(staleStreamingMsg))
            val fakeOrchestrator = FakeChatInferenceOrchestrator()
            fakeOrchestrator.initializeResult = Result.success(listOf(staleStreamingMsg))

            val navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN, sessionId = "session-123"))
            val presenter =
                createPresenter(
                    navigator = navigator,
                    screen = ChatScreen(CodingTopic.KOTLIN, sessionId = "session-123"),
                    modelRepository = fakeModelRepo,
                    sessionRepository = sessionRepo,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val state = expectMostRecentItem() as ChatScreen.State.Active
                val lastMsg = state.messages.last() as ChatMessage.Agent
                assertThat(lastMsg.isStreaming).isFalse()
                assertThat(lastMsg.content).isEqualTo("Interrupted response")
            }
        }

    @Test
    fun `given auto-compaction summarizes after Done - appends system divider and persists metadata`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val sessionRepo = FakeChatSessionRepository()
            val fakeOrchestrator =
                FakeChatInferenceOrchestrator().apply {
                    messageEvents = listOf(ChatInferenceEvent.Token("Answer"), ChatInferenceEvent.Done)
                    compactionOutcome =
                        CompactionOutcome.Summarized(
                            summary = "Summary of early turns",
                            compactedAfterMessageId = "u1",
                            retainedMessageCount = 2,
                            droppedMessageCount = 2,
                        )
                }

            val presenter =
                createPresenter(
                    navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN)),
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    sessionRepository = sessionRepo,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val initialState = expectMostRecentItem() as ChatScreen.State.Active
                initialState.eventSink(ChatScreen.Event.SendMessage("Hello"))

                val finalState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(finalState.isPreparing).isFalse()
                assertThat(finalState.isGenerating).isFalse()
                assertThat(fakeOrchestrator.compactionCalls).isEqualTo(1)
                val lastMessage = finalState.messages.last() as ChatMessage.System
                assertThat(lastMessage.info).isEqualTo(SummarizationContextCompactor.COMPACTION_DIVIDER_TEXT)
                assertThat(sessionRepo.savedCompactionMetadata.last())
                    .isEqualTo("Summary of early turns" to "u1")
            }
        }

    @Test
    fun `given compaction is running - isPreparing is true and SendMessage is ignored`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val compactionGate = CompletableDeferred<Unit>()
            val fakeOrchestrator =
                FakeChatInferenceOrchestrator().apply {
                    messageEvents = listOf(ChatInferenceEvent.Token("Answer"), ChatInferenceEvent.Done)
                    onCompact = { compactionGate.await() }
                }

            val presenter =
                createPresenter(
                    navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN)),
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    sessionRepository = FakeChatSessionRepository(),
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val initialState = expectMostRecentItem() as ChatScreen.State.Active
                initialState.eventSink(ChatScreen.Event.SendMessage("First question"))

                val preparingState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(preparingState.isPreparing).isTrue()
                assertThat(preparingState.isCompacting).isTrue()

                // Attempt to send while compaction is in progress; should be ignored.
                preparingState.eventSink(ChatScreen.Event.SendMessage("Blocked question"))
                assertThat(fakeOrchestrator.sendMessageInputs).containsExactly("First question")

                compactionGate.complete(Unit)
                val settledState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(settledState.isPreparing).isFalse()
                assertThat(settledState.isCompacting).isFalse()
            }
        }

    @Test
    fun `given compactIfNeeded throws after Done - completed Agent message is preserved and isPreparing resets`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val fakeOrchestrator =
                FakeChatInferenceOrchestrator().apply {
                    messageEvents = listOf(ChatInferenceEvent.Token("Valid answer"), ChatInferenceEvent.Done)
                    onCompact = { throw IllegalStateException("Compaction boom") }
                }

            val presenter =
                createPresenter(
                    navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN)),
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    sessionRepository = FakeChatSessionRepository(),
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val initialState = expectMostRecentItem() as ChatScreen.State.Active
                initialState.eventSink(ChatScreen.Event.SendMessage("Hello"))

                val finalState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(finalState.isPreparing).isFalse()
                assertThat(finalState.isGenerating).isFalse()
                val lastMessage = finalState.messages.last() as ChatMessage.Agent
                assertThat(lastMessage.content).isEqualTo("Valid answer")
                assertThat(lastMessage.isStreaming).isFalse()
            }
        }

    @Test
    fun `given saveSession throws during post-compaction save - Agent message is kept and saveErrorMessage is set`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val sessionRepo = FakeChatSessionRepository()
            val fakeOrchestrator =
                FakeChatInferenceOrchestrator().apply {
                    messageEvents = listOf(ChatInferenceEvent.Token("Valid answer"), ChatInferenceEvent.Done)
                    onCompact = { sessionRepo.saveException = IOException("Disk full") }
                    compactionOutcome =
                        CompactionOutcome.Summarized(
                            summary = "Summary",
                            compactedAfterMessageId = "u1",
                            retainedMessageCount = 2,
                            droppedMessageCount = 2,
                        )
                }

            val presenter =
                createPresenter(
                    navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN)),
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    sessionRepository = sessionRepo,
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val initialState = expectMostRecentItem() as ChatScreen.State.Active
                initialState.eventSink(ChatScreen.Event.SendMessage("Hello"))

                val finalState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(finalState.isPreparing).isFalse()
                assertThat(finalState.saveErrorMessage).isEqualTo("Disk full")
                assertThat(finalState.messages.any { it is ChatMessage.Error }).isFalse()
                assertThat(finalState.messages.any { it is ChatMessage.Agent && it.content == "Valid answer" }).isTrue()
            }
        }

    @Test
    fun `given Truncated or Failed compaction outcome - completes cleanly without divider`() =
        runTest {
            val model = testModel(id = "litert-community/gemma-4-E2B-it-litert-lm", downloadStatus = DownloadStatus.DOWNLOADED)
            val fakeModelRepo =
                FakeModelRepository(
                    availableModels = listOf(model),
                    selectedModel = model,
                )
            val fakeOrchestrator =
                FakeChatInferenceOrchestrator().apply {
                    messageEvents = listOf(ChatInferenceEvent.Token("Answer"), ChatInferenceEvent.Done)
                    compactionOutcome = CompactionOutcome.Truncated(retainedMessageCount = 2, droppedMessageCount = 2)
                }

            val presenter =
                createPresenter(
                    navigator = FakeNavigator(ChatScreen(CodingTopic.KOTLIN)),
                    screen = ChatScreen(CodingTopic.KOTLIN),
                    modelRepository = fakeModelRepo,
                    sessionRepository = FakeChatSessionRepository(),
                    chatInferenceOrchestrator = fakeOrchestrator,
                )

            presenter.test {
                val initialState = expectMostRecentItem() as ChatScreen.State.Active
                initialState.eventSink(ChatScreen.Event.SendMessage("Hello"))

                val truncatedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(truncatedState.isPreparing).isFalse()
                assertThat(truncatedState.messages.none { it is ChatMessage.System }).isTrue()

                fakeOrchestrator.compactionOutcome = CompactionOutcome.Failed("Reset failed")
                truncatedState.eventSink(ChatScreen.Event.SendMessage("Follow-up"))

                val failedState = expectMostRecentItem() as ChatScreen.State.Active
                assertThat(failedState.isPreparing).isFalse()
                assertThat(failedState.messages.none { it is ChatMessage.System }).isTrue()
            }
        }
}
