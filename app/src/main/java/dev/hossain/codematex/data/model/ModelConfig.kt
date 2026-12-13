package dev.hossain.codematex.data.model

import kotlinx.serialization.Serializable

/**
 * Immutable configuration parameters for Large Language Model text generation.
 *
 * @property temperature controls randomness in token selection (higher = more creative, lower = more deterministic).
 * @property topK limits sampling pool to the K most probable tokens.
 * @property topP nucleus sampling cumulative probability threshold.
 * @property maxTokens maximum total context window tokens (system prompt, history, and response) for the session.
 */
@Serializable
data class ModelConfig(
    val temperature: Float = 0.7f,
    val topK: Int = 40,
    val topP: Float = 1.0f,
    val maxTokens: Int = 2048,
) {
    companion object {
        const val MIN_DEFAULT_CONTEXT_TOKENS = 4096
        const val MAX_AUTO_CONTEXT_TOKENS = 8192

        /**
         * Returns the default [ModelConfig] for a model with [contextWindow].
         * Uses `contextWindow.coerceIn(MIN_DEFAULT_CONTEXT_TOKENS, MAX_AUTO_CONTEXT_TOKENS)` when
         * [contextWindow] is positive so models like Gemma 4 E2B (8192) are not capped at 2048.
         */
        fun defaultFor(contextWindow: Int): ModelConfig =
            if (contextWindow > 0) {
                ModelConfig(
                    maxTokens = contextWindow.coerceIn(MIN_DEFAULT_CONTEXT_TOKENS, MAX_AUTO_CONTEXT_TOKENS),
                )
            } else {
                ModelConfig()
            }
    }
}
