package com.openminis.app.data

import com.openminis.app.data.model.LLMError
import com.openminis.app.data.model.RateLimitText
import com.openminis.app.provider.ResponseIdleTimeoutSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [FIX-261029-08] GH #503: a slow first answer, and a 429 on the re-send
 * after a timeout. The same vectors as iOS RateLimitRetryTests and Windows
 * `rate_limit_info_like_ios`.
 */
class RateLimitRetryTest {

    // 1_800_000_000 s is Fri, 15 Jan 2027 08:00:00 GMT.
    private val now = 1_800_000_000_000L

    @Test fun `Retry-After is delta-seconds or an HTTP date`() {
        assertEquals(12, RateLimitText.parseRetryAfter("12", now))
        assertEquals(7, RateLimitText.parseRetryAfter("  7 ", now))
        assertEquals(2, RateLimitText.parseRetryAfter("1.2", now))
        assertEquals(0, RateLimitText.parseRetryAfter("-5", now))
        assertEquals(20, RateLimitText.parseRetryAfter("Fri, 15 Jan 2027 08:00:20 GMT", now))
        assertEquals(0, RateLimitText.parseRetryAfter("Fri, 15 Jan 2027 07:59:00 GMT", now))
        assertNull(RateLimitText.parseRetryAfter(null, now))
        assertNull(RateLimitText.parseRetryAfter("soon", now))
    }

    @Test fun `the same model waits Retry-After up to 120 s, else 5 s, and not at all past 120 s`() {
        assertEquals(5, LLMError.RateLimited().sameModelRetryDelaySec)
        assertEquals(1, LLMError.RateLimited(retryAfterSec = 0).sameModelRetryDelaySec)
        assertEquals(12, LLMError.RateLimited(retryAfterSec = 12).sameModelRetryDelaySec)
        assertEquals(120, LLMError.RateLimited(retryAfterSec = 120).sameModelRetryDelaySec)
        assertNull(LLMError.RateLimited(retryAfterSec = 121).sameModelRetryDelaySec)
        assertTrue(
            LLMError.RateLimited(retryAfterSec = 300).message.contains("wait 300 s"),
        )
    }

    @Test fun `the server's words are summarized and secrets redacted`() {
        assertEquals(
            "Server busy: one generation at a time",
            RateLimitText.summarize("""{"error":{"message":"Server busy: one generation at a time","type":"rate_limit"}}"""),
        )
        assertEquals("busy", RateLimitText.summarize("""{"error":"busy"}"""))
        assertEquals("Too many requests", RateLimitText.summarize("Too   many\n requests"))
        assertNull(RateLimitText.summarize("  \n"))
        assertEquals(201, RateLimitText.summarize("x".repeat(500))!!.length)
        val secret = RateLimitText.summarize(
            "quota for key sk-abcdefghijklmnop123 exceeded; Authorization: Bearer eyJhbGciOi.xyz api_key=hunter22secret",
        )!!
        assertFalse(secret, secret.contains("sk-abcdefghijklmnop123") || secret.contains("eyJhbGciOi") || secret.contains("hunter22secret"))
        assertTrue(secret, secret.startsWith("quota for key") && secret.contains("[redacted]"))
        val fromResponse = LLMError.RateLimited.fromResponse("7", """{"error":{"message":"busy"}}""")
        assertEquals(7, fromResponse.retryAfterSec)
        assertEquals("busy", fromResponse.detail)
    }

    @Test fun `the message keeps the timeout that led to the 429`() {
        val bare = LLMError.RateLimited(retryAfterSec = 3, detail = "busy")
        assertEquals("Rate limited — please try again later (HTTP 429, retry after 3 s: busy)", bare.message)
        assertEquals("Rate limited — please try again later (HTTP 429)", LLMError.RateLimited().message)
        val stall = LLMError.TransientError(
            "No response from the server 120 seconds after the request — it had not started answering",
        )
        val chained = bare.withCause(stall)
        assertEquals(
            "No response from the server 120 seconds after the request — it had not started answering; " +
                "the retry was rate limited (HTTP 429, retry after 3 s: busy)",
            chained.message,
        )
        assertSame("the first cause is kept", chained, chained.withCause(LLMError.NetworkError(RuntimeException("x"))))
        val second = LLMError.RateLimited(detail = "still busy")
        assertTrue(second.withCause(chained).priorCause!!.startsWith("No response from the server 120 seconds"))
        assertNull("a bare 429 adds nothing", second.withCause(bare).priorCause)
        assertSame(bare, bare.withCause(null))
        assertEquals(
            "Timed out; the retry was rate limited (HTTP 429, retry after 3 s: busy)",
            bare.withCause(LLMError.TransientError("Timed out.")).message,
        )
        assertTrue(bare.isFallbackable && !bare.isRetryable)
        assertEquals("Rate limited", bare.fallbackReason)
    }

    @Test fun `429 backoff honours Retry-After up to 120 s, past that no retry, else 5-10-20-40-60`() {
        assertEquals(listOf(5, 10, 20, 40, 60), (1..5).map { LLMError.RateLimited().retryDelaySec(it) })
        assertEquals(12, LLMError.RateLimited(retryAfterSec = 12).retryDelaySec(3))
        assertEquals(90, LLMError.RateLimited(retryAfterSec = 90).retryDelaySec(1))
        assertNull(LLMError.RateLimited(retryAfterSec = 300).retryDelaySec(1))
        assertEquals(1, LLMError.RateLimited(retryAfterSec = 0).retryDelaySec(1))
    }

    @Test fun `a large request is given 1_2 s per 1000 tokens for its first byte, up to 600 s`() {
        fun w(idle: Int, tokens: Int) = ResponseIdleTimeoutSetting.firstAnswerWaitSeconds(idle, tokens)
        assertEquals(
            listOf(120, 120, 360, 600, 600, 900, 300, 120),
            listOf(w(120, 0), w(120, 50_000), w(120, 300_000), w(120, 500_000), w(120, 1_000_000), w(900, 300_000), w(300, 200_000), w(120, -5)),
        )
    }

    @Test fun `a re-send after a timeout waits 3 s, other retries keep the 2-5-10-20-40 ladder`() {
        val vm = com.openminis.app.ui.chat.ChatViewModel
        val timeout = LLMError.TransientError("No response from the server 120 seconds after the request — it had not started answering")
        val readTimeout = LLMError.NetworkError(java.net.SocketTimeoutException("timeout"))
        val http503 = LLMError.TransientError("[503] busy", httpStatus = 503)
        val reset = LLMError.NetworkError(java.io.IOException("connection reset"))
        assertEquals(listOf(3, 3, 2, 2), listOf(timeout, readTimeout, http503, reset).map { vm.autoRetryDelaySec(0, it) })
        assertEquals(listOf(5, 10), listOf(1, 2).map { vm.autoRetryDelaySec(it, timeout) })
        val src = ProductionSourcesProbe.chatViewModel()
        assertTrue(src.contains("val delaySec = autoRetryDelaySec(retryAttempt, actual)"))
        assertTrue("the agent loop hands the request size to the provider",
            src.contains("?.expectedPromptTokens = dispatchInputTokens"))
        assertTrue("a 429 with nowhere to fall back retries the same model with backoff",
            src.contains("if (limited != null && limitedWait != null) {")
                && src.contains("rateLimitRetryCount < com.openminis.app.data.model.RateLimitText.MAX_RATE_LIMIT_RETRIES"))
        assertTrue("and the final error keeps its cause", src.contains("throw finalError  // re-throw unwrapped, all fallbacks exhausted"))
        // A session bound to one model (no group) retries the same model
        // before its default-group route takes the 429 to another vendor.
        assertTrue(src.contains("val sameModelFirst = limited != null && limitedWait != null &&\n" +
            "                        _selectedGroupId.value == null"))
        assertTrue(src.contains("val nextCandidate = if (!shouldFallback || sameModelFirst) {"))
    }

    @Test fun `concurrency wording retries five times, plain auth does not`() {
        val vm = com.openminis.app.ui.chat.ChatViewModel
        assertEquals(listOf(2, 5, 10, 20, 40), vm.AUTO_RETRY_DELAYS_SEC.toList())
        val conc = LLMError.ProviderError("[403] concurrency limit exceeded", httpStatus = 403)
        assertTrue(conc.isConcurrencyLimited && conc.isRetryable && !conc.isFallbackable)
        val concCn = LLMError.InvalidApiKey("HTTP 403: 并发数已达上限，请排队")
        assertTrue(concCn.isRetryable && !concCn.isFallbackable)
        val auth = LLMError.InvalidApiKey("HTTP 401: invalid api key")
        assertTrue(!auth.isRetryable && auth.isFallbackable)
    }
}

private object ProductionSourcesProbe {
    fun chatViewModel(): String = com.openminis.app.ProductionSources.read("ui/chat/ChatViewModel.kt")
}
