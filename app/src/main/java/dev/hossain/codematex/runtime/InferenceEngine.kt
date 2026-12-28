package dev.hossain.codematex.runtime

import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.MessageCallback
import timber.log.Timber

/**
 * Wrapper around the native LiteRT-LM [Engine].
 *
 * This interface exists purely to make the runtime testable: the real implementation
 * delegates to the native object, while fakes can simulate engine behavior without
 * loading JNI libraries.
 */
interface InferenceEngine {
    /**
     * Initializes the engine after creation. Must be called before creating conversations.
     */
    fun initialize()

    /**
     * Creates a new conversation with the given [config].
     */
    fun createConversation(config: ConversationConfig): InferenceConversation

    /**
     * Releases native resources held by the engine.
     */
    fun close()
}

/**
 * Wrapper around the native LiteRT-LM [com.google.ai.edge.litertlm.Conversation].
 */
interface InferenceConversation {
    /**
     * Sends [input] to the model and streams tokens through [callback].
     */
    fun sendMessageAsync(
        input: String,
        callback: MessageCallback,
    )

    /**
     * Cancels an in-flight inference request.
     */
    fun cancelProcess()

    /**
     * Returns the number of tokens currently held in the conversation's KV-cache context.
     *
     * Implementations must be defensive: a native failure returns
     * [TOKEN_COUNT_UNAVAILABLE] instead of throwing.
     *
     * Callers must not invoke this while [sendMessageAsync] is streaming. Reading after the
     * terminal callback (onDone/onError) is the safe default.
     */
    fun getTokenCount(): Int = TOKEN_COUNT_UNAVAILABLE

    /**
     * Releases native resources held by the conversation.
     */
    fun close()
}

/**
 * Sentinel returned by [InferenceConversation.getTokenCount] when the native count is
 * unavailable (closed conversation, unsupported runtime, or a JNI failure).
 */
const val TOKEN_COUNT_UNAVAILABLE: Int = -1

/**
 * Default implementation that forwards calls to the native LiteRT-LM [Engine].
 */
class DefaultInferenceEngine internal constructor(
    private val initAction: () -> Unit,
    private val createConversationAction: (ConversationConfig) -> InferenceConversation,
    private val closeAction: () -> Unit,
) : InferenceEngine {
    private val stateLock = Any()
    private var isClosed = false

    constructor(engine: Engine) : this(
        initAction = { engine.initialize() },
        createConversationAction = { config -> DefaultInferenceConversation(engine.createConversation(config)) },
        closeAction = { engine.close() },
    )

    override fun initialize() {
        synchronized(stateLock) {
            check(!isClosed) { "Cannot initialize a closed engine." }
            initAction()
        }
    }

    override fun createConversation(config: ConversationConfig): InferenceConversation {
        synchronized(stateLock) {
            check(!isClosed) { "Cannot create conversation from a closed engine." }
            return createConversationAction(config)
        }
    }

    override fun close() {
        synchronized(stateLock) {
            if (isClosed) return
            isClosed = true
            closeAction()
        }
    }
}

/**
 * Default implementation that forwards calls to the native LiteRT-LM [com.google.ai.edge.litertlm.Conversation].
 */
class DefaultInferenceConversation internal constructor(
    private val sendAction: (String, MessageCallback) -> Unit,
    private val cancelAction: () -> Unit,
    private val closeAction: () -> Unit,
    private val tokenCountAction: () -> Int = { TOKEN_COUNT_UNAVAILABLE },
) : InferenceConversation {
    private val stateLock = Any()
    private var isClosed = false

    /** Guards against log spam when a caller polls the count while the runtime keeps failing. */
    private var hasLoggedTokenCountFailure = false

    constructor(conversation: Conversation) : this(
        sendAction = { input, callback ->
            // LiteRT-LM 0.21.0 deprecates sendMessageAsync in favor of sendMessageStream.
            // Kept for now to preserve existing MessageCallback retention (JNI GC race guard)
            // and InferenceConversation contract; migrate in a dedicated refactor.
            @Suppress("DEPRECATION")
            conversation.sendMessageAsync(input, callback)
        },
        cancelAction = { conversation.cancelProcess() },
        closeAction = { conversation.close() },
        tokenCountAction = { conversation.getTokenCount() },
    )

    override fun sendMessageAsync(
        input: String,
        callback: MessageCallback,
    ) {
        synchronized(stateLock) {
            check(!isClosed) { "Cannot send message on a closed conversation." }
            sendAction(input, callback)
        }
    }

    override fun cancelProcess() {
        synchronized(stateLock) {
            if (isClosed) return
            cancelAction()
        }
    }

    override fun getTokenCount(): Int {
        // Serialize the closed check and the native read on the same lock that guards close().
        // A native read after close() would be a use-after-free, and try-catch cannot protect
        // against that.
        synchronized(stateLock) {
            if (isClosed) return TOKEN_COUNT_UNAVAILABLE
            return try {
                val count = tokenCountAction()
                // The native runtime reports 0 before any turn and never a negative value; treat
                // anything else as unavailable so callers can distinguish "unknown" from "empty".
                if (count >= 0) {
                    hasLoggedTokenCountFailure = false
                    count
                } else {
                    TOKEN_COUNT_UNAVAILABLE
                }
            } catch (e: Exception) {
                // Polled by telemetry, so log the first failure per conversation and stay quiet after.
                if (hasLoggedTokenCountFailure) {
                    Timber.d(e, "InferenceEngine: Native token count still unavailable")
                } else {
                    hasLoggedTokenCountFailure = true
                    Timber.w(e, "InferenceEngine: Native token count unavailable")
                }
                TOKEN_COUNT_UNAVAILABLE
            }
        }
    }

    override fun close() {
        synchronized(stateLock) {
            if (isClosed) return
            isClosed = true
            closeAction()
        }
    }
}
