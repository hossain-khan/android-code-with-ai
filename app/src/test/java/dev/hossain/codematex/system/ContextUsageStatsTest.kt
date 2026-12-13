package dev.hossain.codematex.system

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ContextUsageStatsTest {
    @Test
    fun `calculates fraction and percentage correctly`() {
        val stats = ContextUsageStats(usedTokens = 2048, maxTokens = 8192)
        assertThat(stats.fraction).isWithin(0.001f).of(0.25f)
        assertThat(stats.percent).isEqualTo(25)
    }

    @Test
    fun `handles zero max tokens safely without division by zero`() {
        val stats = ContextUsageStats(usedTokens = 100, maxTokens = 0)
        assertThat(stats.fraction).isWithin(0.001f).of(0f)
        assertThat(stats.percent).isEqualTo(0)
    }

    @Test
    fun `clamps fraction to 1 when used tokens exceeds max tokens`() {
        val stats = ContextUsageStats(usedTokens = 10000, maxTokens = 8192)
        assertThat(stats.fraction).isWithin(0.001f).of(1.0f)
        assertThat(stats.percent).isEqualTo(100)
    }

    @Test
    fun `formats token counts with thousands separators`() {
        val stats = ContextUsageStats(usedTokens = 1420, maxTokens = 32768)
        assertThat(stats.formattedUsedTokens).isEqualTo("1,420")
        assertThat(stats.formattedMaxTokens).isEqualTo("32,768")
    }

    @Test
    fun `rounds percentage to the nearest whole number`() {
        val stats = ContextUsageStats(usedTokens = 2049, maxTokens = 8192)

        // Rounds to nearest: 2047/8192 = 24.99% -> 25 (truncation would give 24).
        assertThat(stats.percent).isEqualTo(25)
        assertThat(ContextUsageStats(usedTokens = 6145, maxTokens = 8192).percent).isEqualTo(75)
        assertThat(ContextUsageStats(usedTokens = 2047, maxTokens = 8192).percent).isEqualTo(25)
    }

    @Test
    fun `near-limit threshold starts at seventy five percent`() {
        assertThat(ContextUsageStats(usedTokens = 6139, maxTokens = 8192).isNearLimit).isFalse() // 74.9%
        assertThat(ContextUsageStats(usedTokens = 6144, maxTokens = 8192).isNearLimit).isTrue() // 75.0%
        assertThat(ContextUsageStats(usedTokens = 6144, maxTokens = 8192).isCritical).isFalse()
    }

    @Test
    fun `critical threshold starts at ninety percent`() {
        assertThat(ContextUsageStats(usedTokens = 7372, maxTokens = 8192).isCritical).isFalse() // 89.99%
        assertThat(ContextUsageStats(usedTokens = 7373, maxTokens = 8192).isCritical).isTrue() // 90.0%
        assertThat(ContextUsageStats(usedTokens = 7373, maxTokens = 8192).isNearLimit).isTrue()
    }

    @Test
    fun `estimated values are prefixed and flagged in the accessibility label`() {
        val estimated = ContextUsageStats(usedTokens = 1234, maxTokens = 4096, isEstimated = true)

        assertThat(estimated.formattedUsedTokens).isEqualTo("~1,234")
        assertThat(estimated.accessibleLabel).isEqualTo("Context used: ~1,234 of 4,096 tokens (30%, estimated)")
    }

    @Test
    fun `native values produce an accessibility label without the estimate marker`() {
        val stats = ContextUsageStats(usedTokens = 1234, maxTokens = 4096)

        assertThat(stats.accessibleLabel).isEqualTo("Context used: 1,234 of 4,096 tokens (30%)")
    }
}
