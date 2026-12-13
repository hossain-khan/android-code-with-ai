package dev.hossain.codematex.runtime

import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.MessageCallback

class FakeInferenceConversation(
    val config: ConversationConfig? = null,
) : InferenceConversation {
    data class SentMessage(
        val input: String,
        val callback: MessageCallback,
    )

    val sentMessages = mutableListOf<SentMessage>()
    var cancelled = false
    var closed = false

    /** Value returned by [getTokenCount]; set to a negative number to simulate a native failure. */
    var tokenCountValue: Int = 0
    var tokenCountToThrow: Throwable? = null

    override fun getTokenCount(): Int {
        tokenCountToThrow?.let { throw it }
        return tokenCountValue
    }

    override fun sendMessageAsync(
        input: String,
        callback: MessageCallback,
    ) {
        sentMessages.add(SentMessage(input, callback))
    }

    override fun cancelProcess() {
        cancelled = true
    }

    override fun close() {
        closed = true
    }
}
