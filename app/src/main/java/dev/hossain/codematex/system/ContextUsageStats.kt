package dev.hossain.codematex.system

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Snapshot of conversation context window token consumption.
 *
 * @property usedTokens Tokens currently held in context. Comes from the native conversation when
 *   available, otherwise from [dev.hossain.codematex.util.TokenEstimator].
 * @property maxTokens Context capacity the engine was created with (`maxNumTokens`). Callers fall
 *   back to the model's catalog `contextWindow` only when no engine is loaded, so the value can
 *   describe the catalog capability in that case.
 * @property isEstimated `true` when [usedTokens] is a character-based estimate rather than the
 *   native token count.
 */
@Immutable
@Serializable
data class ContextUsageStats(
    val usedTokens: Int,
    val maxTokens: Int,
    val isEstimated: Boolean = false,
) {
    /**
     * Fraction of context capacity consumed, clamped between `0.0f` and `1.0f`.
     */
    val fraction: Float
        get() = if (maxTokens > 0) (usedTokens.toFloat() / maxTokens).coerceIn(0f, 1f) else 0f

    /**
     * Percentage of context capacity consumed, rounded to a whole number (0 to 100).
     */
    val percent: Int
        get() = (fraction * 100).roundToInt()

    /**
     * `true` once the context is at or past the compaction threshold (75%).
     */
    val isNearLimit: Boolean
        get() = fraction >= NEAR_LIMIT_FRACTION

    /**
     * `true` once the context is critically full (90%).
     */
    val isCritical: Boolean
        get() = fraction >= CRITICAL_FRACTION

    /**
     * Formatted count of used tokens with thousands separators (e.g. `"1,420"`).
     * Prefixed with `"~"` when the value is an estimate.
     */
    val formattedUsedTokens: String
        get() = (if (isEstimated) "~" else "") + String.format(Locale.US, "%,d", usedTokens)

    /**
     * Formatted maximum capacity with thousands separators (e.g. `"8,192"`, `"32,768"`).
     */
    val formattedMaxTokens: String
        get() = String.format(Locale.US, "%,d", maxTokens)

    /**
     * Accessibility description, for example "Context used: 1,234 of 4,096 tokens (30%, estimated)".
     */
    val accessibleLabel: String
        get() {
            val estimatedSuffix = if (isEstimated) ", estimated" else ""
            return "Context used: $formattedUsedTokens of $formattedMaxTokens tokens ($percent%$estimatedSuffix)"
        }

    companion object {
        /** Compaction threshold shared with the automatic compaction work in #536. */
        const val NEAR_LIMIT_FRACTION = 0.75f

        /** Critical threshold used for warning colors. */
        const val CRITICAL_FRACTION = 0.90f
    }
}
