package com.openminis.app.data.model

sealed class LLMError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidApiKey(val detail: String = "") : LLMError(if (detail.isBlank()) "Invalid API key" else "Invalid API key: $detail")
    class NetworkError(cause: Throwable) : LLMError("Network error: ${cause.message}", cause)
    /**
     * [T-fallback-5xx-status] [httpStatus] carries the real response code when
     * the error came from an HTTP response, null for errors that did not
     * (decoding, safety rejections, non-JSON image bodies). Structured on
     * purpose: the mappers format their messages three different ways
     * (`[503] …` for OpenAI JSON bodies, `HTTP 522: …` for non-JSON bodies,
     * `Gemini API error 500: …`, `[overloaded_error] …` for Anthropic), and
     * parsing the code back out of prose is exactly how a Cloudflare 522 with
     * an HTML body stopped triggering group fallback.
     */
    class ProviderError(val detail: String, val httpStatus: Int? = null) :
        LLMError("Provider error: $detail")
    class DecodingError(cause: Throwable) : LLMError("Decoding error: ${cause.message}", cause)
    /**
     * [FIX-261029-08] HTTP 429, with what the server said ([retryAfterSec] from
     * Retry-After, [detail] a redacted one-line summary of the body) and, when
     * it answered a re-send, what made the re-send necessary ([priorCause]) -
     * GH #503 ended on a bare "Rate limited" after a timeout was the real
     * problem. Same rules and wording as iOS / Windows `RateLimitInfo`.
     */
    class RateLimited(
        val retryAfterSec: Int? = null,
        val detail: String? = null,
        val priorCause: String? = null,
    ) : LLMError(RateLimitText.message(retryAfterSec, detail, priorCause)) {
        /**
         * Seconds to wait before the one retry on the same model, or null when
         * the server asked for longer than [RateLimitText.MAX_SAME_MODEL_WAIT_SEC]
         * (a retry before its own time would only be refused again).
         */
        val sameModelRetryDelaySec: Int?
            get() = when (val ra = retryAfterSec) {
                null -> RateLimitText.DEFAULT_SAME_MODEL_WAIT_SEC
                else -> if (ra <= RateLimitText.MAX_SAME_MODEL_WAIT_SEC) maxOf(1, ra) else null
            }

        /**
         * [T-429-backoff] Wait before same-model retry [attempt] (1-based)
         * after this 429: the server's Retry-After when it sends one,
         * otherwise the 5/10/20/40/60 s ladder. Relay endpoints cap pending
         * requests per key and the agent loop sends tool rounds back to
         * back, so one retry was not enough.
         *
         * A Retry-After past [RateLimitText.MAX_SAME_MODEL_WAIT_SEC] returns
         * null: no automatic retry. Retrying earlier than the server asked
         * (the old behaviour capped the wait at 60 s) only earns another 429
         * and burns quota; the error surfaces at once and names the wait.
         */
        fun retryDelaySec(attempt: Int): Int? {
            retryAfterSec?.let {
                return if (it <= RateLimitText.MAX_SAME_MODEL_WAIT_SEC) maxOf(1, it) else null
            }
            val idx = attempt.coerceIn(1, RateLimitText.BACKOFF_SEC.size) - 1
            return RateLimitText.BACKOFF_SEC[idx]
        }

        /**
         * This 429 as the answer to a re-send that [prior] made necessary. A
         * 429 that already names a cause is unchanged; a bare prior 429 adds
         * nothing; a prior 429 with a cause hands it on.
         */
        fun withCause(prior: Throwable?): RateLimited {
            if (priorCause != null || prior == null) return this
            val text = when (prior) {
                is RateLimited -> prior.priorCause ?: return this
                is LLMError -> prior.causeText
                else -> prior.message ?: prior.javaClass.simpleName
            }
            return RateLimited(retryAfterSec, detail, text)
        }

        companion object {
            /** The 429 for a response with this Retry-After header and body. */
            fun fromResponse(retryAfter: String?, body: String, nowMs: Long = System.currentTimeMillis()): RateLimited =
                RateLimited(RateLimitText.parseRetryAfter(retryAfter, nowMs), RateLimitText.summarize(body))
        }
    }
    /**
     * [T-android-503-fallback] Retry-worthy failure. [httpStatus] carries the
     * response code ONLY when the failure was a real HTTP response from the
     * provider; it stays null for failures that never got one — a dropped
     * connection, a TTFB timeout, an empty stream. That distinction is what
     * lets group fallback treat a provider-side 5xx as "this model is down,
     * try the next one" without also treating the user's own dead network as
     * a reason to switch models (a switch that could not possibly help).
     */
    class TransientError(val detail: String, val httpStatus: Int? = null) :
        LLMError("Transient error: $detail")
    /**
     * [T-android-tls-trust-error] The server's certificate was rejected
     * (com.openminis.app.provider.TlsFailure). Not retryable - the same
     * handshake fails the same way every time - but fallback may help, since
     * another group member is usually another host. The message names the host
     * and what to check, and keeps the raw reason for support.
     */
    class CertificateError(
        val host: String,
        val kind: com.openminis.app.provider.TlsFailure.Kind,
        cause: Throwable,
    ) : LLMError(CertificateErrorText.describe(kind, host) + "\n(${cause.message})", cause)
    class Cancelled : LLMError("Request was cancelled")
    class Unknown(cause: Throwable?) : LLMError("Unknown error: ${cause?.message}", cause)

    /**
     * [FIX-261029-08] This error as the cause of a later one: a transient's
     * detail without the "Transient error:" prefix, a 429's own cause.
     */
    val causeText: String
        get() = when (this) {
            is TransientError -> detail
            is RateLimited -> priorCause ?: (message ?: "Rate limited")
            else -> message ?: javaClass.simpleName
        }

    /** Pure connectivity failure — the request didn't land at all. */
    val isNetworkError: Boolean get() = this is NetworkError

    /**
     * The provider refused because too many requests are in flight for
     * this key/account (concurrency cap), whatever HTTP status it used.
     * Wording-based: relays report this as 400/403/429/503 with prose
     * like "concurrency limit" / "too many concurrent requests" / 并发 /
     * 排队. A plain 401/403 auth failure carries none of these phrases
     * and stays non-retryable. Mirrors iOS `isConcurrencyLimited`.
     */
    val isConcurrencyLimited: Boolean
        get() {
            if (this is RateLimited) return false
            val text = (message ?: "").lowercase()
            return CONCURRENCY_PHRASES.any { it in text }
        }

    /** Worth retrying on the same provider (bounded backoff). Auth
     *  failures (401/403) retry only on explicit concurrency wording. */
    val isRetryable: Boolean
        get() = this is NetworkError || this is TransientError || isConcurrencyLimited

    /** Should immediately fall back to the next model in the group — same model won't help.
     *  Concurrency refusals retry on the same model first instead. */
    val isFallbackable: Boolean
        get() = !isConcurrencyLimited &&
            (this is RateLimited || this is InvalidApiKey || this is ProviderError || this is CertificateError)

    /**
     * [T-android-503-fallback] A confirmed HTTP 5xx from the provider, as a
     * structured status rather than a substring of the message.
     *
     * Two shapes carry one. [ProviderError] is how a 5xx that is known to be
     * permanent for this model arrives (e.g. OpenAI's 503 +
     * `no_available_providers`), and its status is only recoverable from the
     * `[503] …` prefix its mapper writes. [TransientError] carries the code
     * directly in [TransientError.httpStatus].
     *
     * Anchored parsing matters here: the previous check scanned the whole
     * detail with `[5][0-9]{2}`, so a message mentioning "5000 tokens" read as
     * a server error. Only the leading `[<code>]` written by `mapHttpError` is
     * accepted.
     */
    val httpServerErrorStatus: Int?
        get() = when (this) {
            is TransientError -> httpStatus?.takeIf { it in 500..599 }
            // Structured code first; the `[<code>]` prefix is only a fallback
            // for a ProviderError built somewhere that did not thread the
            // status through. It never matches a bare number inside prose.
            is ProviderError -> httpStatus?.takeIf { it in 500..599 }
                ?: LEADING_STATUS.find(detail)
                    ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 500..599 }
            else -> null
        }

    /** True for a failure the provider answered with a 5xx status code. */
    val isHttpServerError: Boolean get() = httpServerErrorStatus != null

    private companion object {
        /**
         * Matches only a status code in the leading `[<code>]` position that
         * `mapHttpError` emits — never a number that merely appears somewhere
         * inside the provider's prose.
         */
        val LEADING_STATUS = Regex("""^\[(\d{3})\]""")
        val CONCURRENCY_PHRASES = listOf(
            "concurrency", "concurrent", "too many requests",
            "too many pending", "pending requests", "request queue",
            "queued requests", "queue is full", "并发", "排队", "请求过多",
        )
    }

    /** Short user-facing reason shown when a fallback engages. */
    val fallbackReason: String
        get() = when (this) {
            is RateLimited -> "Rate limited"
            is InvalidApiKey -> "Invalid API key"
            is ProviderError -> "Provider error"
            is TransientError -> "Transient error"
            is NetworkError -> "Network error"
            is CertificateError -> "Certificate not trusted ($host)"
            is DecodingError -> "Decoding error"
            is Cancelled -> "Cancelled"
            is Unknown -> "Unknown error"
        }
}

/**
 * [FIX-261029-08] Wording and parsing for [LLMError.RateLimited], the same as
 * iOS `RateLimitInfo` and Windows `minis_core::RateLimitInfo`.
 */
object RateLimitText {
    /** The longest Retry-After the same model is retried after. Past this
     *  the 429 surfaces at once instead of being retried early. */
    const val MAX_SAME_MODEL_WAIT_SEC = 120
    /** The wait when the server sends no Retry-After. */
    const val DEFAULT_SAME_MODEL_WAIT_SEC = 5
    /** [T-429-backoff] Same-model retries after a 429 before giving up. */
    const val MAX_RATE_LIMIT_RETRIES = 5
    /** [T-429-backoff] Backoff when the server sends no Retry-After. */
    val BACKOFF_SEC = intArrayOf(5, 10, 20, 40, 60)

    fun message(retryAfterSec: Int?, detail: String?, priorCause: String?): String {
        val status = buildString {
            append("HTTP 429")
            if (retryAfterSec != null) append(", retry after $retryAfterSec s")
            if (detail != null) append(": $detail")
        }
        // A cause that ends a sentence would read "answering.; the retry".
        val base = if (priorCause != null) "${priorCause.trimEnd { it == '.' || it == '。' || it.isWhitespace() }}; the retry was rate limited ($status)"
        else "Rate limited — please try again later ($status)"
        // Past the automatic-retry ceiling there is no countdown coming:
        // say how long the server asked for, in plain terms.
        return if (retryAfterSec != null && retryAfterSec > MAX_SAME_MODEL_WAIT_SEC) {
            "$base — the server asked to wait $retryAfterSec s, so this was not retried automatically; " +
                "try again in about ${retryAfterSec / 60} min"
        } else base
    }

    /**
     * Retry-After as seconds from [nowMs]: "120", or an HTTP date ("Wed, 21 Oct
     * 2026 07:28:00 GMT"). null when absent or unreadable; a past date is 0.
     */
    fun parseRetryAfter(raw: String?, nowMs: Long): Int? {
        val v = raw?.trim().orEmpty()
        if (v.isEmpty()) return null
        v.toLongOrNull()?.let { return it.coerceIn(0, Int.MAX_VALUE.toLong()).toInt() }
        v.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { return kotlin.math.ceil(it.coerceAtLeast(0.0)).toInt() }
        val at = runCatching {
            java.time.ZonedDateTime.parse(v, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        }.getOrNull() ?: return null
        return ((at - nowMs).coerceAtLeast(0) + 999).div(1000).toInt()
    }

    /**
     * A one-line summary of a 429 body: the JSON `error.message` (or `error` /
     * `message` string) when there is one, else the text; credential-looking
     * runs redacted, whitespace collapsed, at most 200 characters plus an
     * ellipsis. null for an empty body.
     */
    fun summarize(body: String): String? {
        val fromJson = runCatching {
            val j = org.json.JSONObject(body)
            val err = j.opt("error")
            when {
                err is org.json.JSONObject && err.optString("message").isNotEmpty() -> err.optString("message")
                err is String && err.isNotEmpty() -> err
                j.optString("message").isNotEmpty() -> j.optString("message")
                else -> null
            }
        }.getOrNull()
        val text = redact(fromJson ?: body).split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        if (text.isEmpty()) return null
        return if (text.length > 200) text.take(200) + "…" else text
    }

    private val SECRET_PATTERNS = listOf(
        Regex("(?i)bearer\\s+[A-Za-z0-9._~+/=-]+") to "[redacted]",
        Regex("\\b(sk|pk|rk|key|sess)-[A-Za-z0-9_-]{8,}") to "[redacted]",
        Regex("\\bAIza[0-9A-Za-z_-]{20,}") to "[redacted]",
        Regex("(?i)(api[_-]?key|access[_-]?token|secret|password)([\"']?\\s*[:=]\\s*[\"']?)[^\\s\"',&}]+") to "$1$2[redacted]",
    )

    fun redact(text: String): String =
        SECRET_PATTERNS.fold(text) { acc, (re, repl) -> re.replace(acc, repl) }
}

/**
 * [T-android-tls-trust-error] User-facing text for [LLMError.CertificateError].
 *
 * LLMError lives below any Context, so the localized strings are resolved
 * through a hook MinisApp installs at startup; without it (unit tests, a
 * process that never ran onCreate) the English text below is used.
 */
object CertificateErrorText {
    @Volatile var resolver: ((com.openminis.app.provider.TlsFailure.Kind, String) -> String)? = null

    fun describe(kind: com.openminis.app.provider.TlsFailure.Kind, host: String): String =
        runCatching { resolver?.invoke(kind, host) }.getOrNull() ?: english(kind, host)

    fun english(kind: com.openminis.app.provider.TlsFailure.Kind, host: String): String = when (kind) {
        com.openminis.app.provider.TlsFailure.Kind.UNTRUSTED ->
            "Couldn't verify the security certificate of $host (no trusted root). Common causes: a proxy, VPN " +
                "or packet-capture app re-signing HTTPS (official model services only trust system certificates), " +
                "a self-hosted or relay endpoint with a self-signed certificate or a missing intermediate " +
                "certificate, or a network that intercepts HTTPS. Turn off the capture tool or proxy and retry, " +
                "or check that endpoint's certificate setup."
        com.openminis.app.provider.TlsFailure.Kind.EXPIRED_OR_CLOCK ->
            "The certificate of $host is expired or not yet valid. Check that this phone's date and time are " +
                "correct (turn on automatic time); if they are, the service's certificate has expired."
        com.openminis.app.provider.TlsFailure.Kind.HOSTNAME_MISMATCH ->
            "$host answered with a certificate for a different name, so the connection is probably being " +
                "intercepted (a public Wi-Fi sign-in page, the carrier, or a proxy). Switch networks or turn off " +
                "the proxy and retry."
    }
}

/**
 * A provider refusing the request because `max_tokens` (or its
 * `max_completion_tokens` / `max_output_tokens` spellings) is over what the
 * model accepts: HTTP 400 naming the field and saying it is invalid / too
 * large / over a stated limit. The defaults now ask for 128K, so this is
 * the safety net that makes asking big safe: the caller steps the value
 * down (the limit the message states when it states one, else half) and
 * re-sends on the same model, at most [MAX_STEPS] times, instead of
 * failing or falling back. Pure text logic, mirrored by iOS
 * `MaxTokensDowngrade` (LLMError.swift); the 429 ladder is a different
 * error family ([LLMError.RateLimited]) and never reaches here.
 */
object MaxTokensDowngrade {
    /** Step-downs allowed per model before the error surfaces as before. */
    const val MAX_STEPS = 4

    /** Never step below this: a smaller budget cannot hold a useful reply. */
    const val MIN_TOKENS = 256

    private val FIELD_NAMES = listOf(
        "max_tokens", "max_completion_tokens", "max_output_tokens",
        "maxoutputtokens", "max output tokens", "max tokens",
    )
    private val REJECTION_PHRASES = listOf(
        "invalid", "too large", "too big", "too high", "exceed", "at most",
        "greater than", "maximum allowed", "must be less",
        "less than or equal", "out of range", "valid range", "range of",
    )
    private val MARKED_STATUS = Regex("""(?:\[|http |error |status(?: code)?:? )([1-5]\d\d)\b""")
    private val GROUPED_DIGITS = Regex("""(?<=\d),(?=\d{3}\b)""")
    private val LIMIT_PATTERNS = listOf(
        Regex("""at most (\d+)"""),
        Regex("""no more than (\d+)"""),
        Regex("""less than or equal to (\d+)"""),
        Regex("""(?:<=|≤)\s*(\d+)"""),
        Regex("""(?:maximum|max|limit)(?: allowed)?(?: value| number of output tokens)? (?:is|of|:|=) (\d+)"""),
        Regex("""up to (\d+) (?:output |completion )?tokens"""),
        Regex("""\d+ > (\d+)"""),
        Regex("""\[\s*\d+\s*,\s*(\d+)\s*\]"""),
    )

    /**
     * Whether [message] is this rejection. A known HTTP status other than
     * 400 rules it out; so does an explicit status marker in the text
     * (`[401]`, `HTTP 403`, `error 404`) — providers that lose the status
     * still match on the wording.
     */
    fun isRejection(message: String, statusCode: Int? = null): Boolean {
        if (statusCode != null && statusCode != 400) return false
        val text = message.lowercase()
        // "Unsupported parameter: 'max_tokens' is not supported ... Use
        // 'max_completion_tokens' instead" is about the parameter NAME;
        // sending a smaller number under the same name changes nothing.
        if ("not supported" in text && "instead" in text) return false
        val marked = MARKED_STATUS.find(text)?.groupValues?.get(1)?.toIntOrNull()
        if (marked != null && marked != 400) return false
        if (FIELD_NAMES.none { it in text }) return false
        return REJECTION_PHRASES.any { it in text }
    }

    /**
     * The next value to send after this rejection, or null when the
     * message is not one / [current] is already at the floor. The limit
     * stated in the message wins when it is usable (below [current], at
     * or above the floor); otherwise half of [current].
     */
    fun nextTokens(message: String, current: Int, statusCode: Int? = null): Int? {
        if (current <= MIN_TOKENS || !isRejection(message, statusCode)) return null
        statedLimit(message, current)?.let { return it }
        val halved = maxOf(MIN_TOKENS, current / 2)
        return if (halved < current) halved else null
    }

    /**
     * The output limit the message states ("at most 16384", "<= 8192",
     * "128000 > 64000", "valid range [1, 8192]"), when one is stated and
     * usable. The largest candidate below [current] wins: anchored
     * patterns only, so a stray number elsewhere in the prose (a context
     * window, a request id) is not mistaken for the limit.
     */
    fun statedLimit(message: String, current: Int): Int? {
        val text = GROUPED_DIGITS.replace(message.lowercase(), "")
        var best: Int? = null
        for (pattern in LIMIT_PATTERNS) {
            for (match in pattern.findAll(text)) {
                val n = match.groupValues.getOrNull(1)?.toIntOrNull() ?: continue
                if (n < MIN_TOKENS || n >= current) continue
                if (best == null || n > best) best = n
            }
        }
        return best
    }
}
