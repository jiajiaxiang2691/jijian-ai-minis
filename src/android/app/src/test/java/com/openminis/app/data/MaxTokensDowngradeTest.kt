package com.openminis.app.data

import com.openminis.app.data.model.MaxTokensDowngrade
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A provider refusing the 128K default max_tokens gets a stepped-down
 * re-send (the limit its message states, else half), never a hard failure;
 * anything that is not that rejection — a 429, an auth error, the
 * parameter-NAME complaint — is left to its own path. Mirrors the iOS
 * MaxTokensDowngradeTests cases.
 */
class MaxTokensDowngradeTest {

    private fun next(message: String, current: Int, status: Int? = null) =
        MaxTokensDowngrade.nextTokens(message, current, status)

    @Test
    fun `stated limits win, one per provider spelling`() {
        assertEquals(16_384, next(
            "max_tokens is too large: 128000. This model supports at most 16384 completion tokens.",
            128_000, 400))
        assertEquals(64_000, next(
            "max_tokens: 128000 > 64000, which is the maximum allowed number of output tokens",
            128_000))
        assertEquals(8_192, next("maxOutputTokens must be less than or equal to 8192", 128_000, 400))
        assertEquals(8_192, next(
            "Invalid max_tokens value, valid range of max_tokens is [1, 8192]", 128_000, 400))
        assertEquals(16_384, next(
            "max_tokens exceeds the maximum allowed value of 16,384", 128_000, 400))
    }

    @Test
    fun `no stated limit halves, floored at 256`() {
        assertEquals(64_000, next("max_completion_tokens is invalid for this model", 128_000, 400))
        assertEquals(256, next("max_tokens too large", 512, 400))
        assertNull(next("max_tokens too large", 256, 400))
        // A stated limit above what was sent is not usable: halve instead.
        assertEquals(64_000, next("max_tokens must be less than or equal to 200000", 128_000, 400))
        assertEquals(4, MaxTokensDowngrade.MAX_STEPS)
        assertEquals(256, MaxTokensDowngrade.MIN_TOKENS)
    }

    @Test
    fun `not this rejection`() {
        assertNull(next(
            "Unsupported parameter: 'max_tokens' is not supported with this model. " +
                "Use 'max_completion_tokens' instead.", 128_000, 400))
        assertNull(next("[401] max_tokens invalid", 128_000))
        assertNull(next("max_tokens invalid", 128_000, 429))
        assertNull(next("rate limit exceeded, retry later", 128_000, 429))
        assertNull(next("context length exceeded: prompt too large", 128_000, 400))
    }
}
