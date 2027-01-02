import Foundation

enum LLMError: LocalizedError {
    case invalidAPIKey(detail: String = "")
    case networkError(underlying: Error)
    case providerError(message: String)
    /// Transient server-side errors (HTTP 500/502/503/504/529) that should be
    /// retried on the same model rather than triggering a group fallback.
    ///
    /// [T-fallback-503-budget] `statusCode` is the HTTP status the mapping site
    /// actually saw, and is nil for transient conditions with no HTTP response
    /// of their own (stall/TTFB timeouts, empty responses, compaction breaches).
    /// It exists so the fallback planner can tell "the upstream answered 503,
    /// this model has no capacity" from "our link/stream misbehaved" WITHOUT
    /// substring-matching a body that may legitimately contain "503".
    case transientError(message: String, statusCode: Int? = nil)
    case decodingError(underlying: Error)
    /// [FIX-261029-08] HTTP 429. Carries what the server said (Retry-After,
    /// a redacted summary of its body) and, when the 429 answered a re-send,
    /// what made that re-send necessary - so the user is not left with a bare
    /// "Rate limited" after a timeout was the real problem (GH #503).
    case rateLimited(RateLimitInfo = RateLimitInfo())
    case cancelled
    case unknown(underlying: Error?)

    var errorDescription: String? {
        switch self {
        case .invalidAPIKey(let detail):
            return detail.isEmpty ? "Invalid API key" : "Invalid API key: \(detail)"
        case .networkError(let error):
            return "Network error: \(error.localizedDescription)"
        case .providerError(let message):
            return "Provider error: \(message)"
        case .transientError(let message, _):
            return "Service temporarily unavailable: \(message)"
        case .decodingError(let error):
            return "Decoding error: \(error.localizedDescription)"
        case .rateLimited(let info):
            return info.message
        case .cancelled:
            return "Request was cancelled"
        case .unknown(let error):
            return "Unknown error: \(error?.localizedDescription ?? "no details")"
        }
    }

    var isNetworkError: Bool {
        if case .networkError = self { return true }
        return false
    }

    /// [T-bgfix-net] NSURLErrorTimedOut (-1001) wrapped as a network error.
    /// In the background this must not burn the retry ladder: each attempt
    /// holds the process awake against the CPU/time budget.
    var isURLTimeout: Bool {
        guard case .networkError(let underlying) = self else { return false }
        if let urlError = underlying as? URLError { return urlError.code == .timedOut }
        let ns = underlying as NSError
        return ns.domain == NSURLErrorDomain && ns.code == NSURLErrorTimedOut
    }

    /// The provider refused because too many requests are in flight for
    /// this key/account (concurrency cap), whatever HTTP status it used.
    /// Wording-based on purpose: relays report this as 400/403/429/503
    /// with prose like "concurrency limit" / "too many concurrent
    /// requests" / 并发 / 排队. A plain 401/403 auth failure carries none
    /// of these phrases and stays non-retryable.
    var isConcurrencyLimited: Bool {
        if case .rateLimited = self { return false }
        let text = (errorDescription ?? "").lowercased()
        let phrases = [
            "concurrency", "concurrent", "too many requests",
            "too many pending", "pending requests", "request queue",
            "queued requests", "queue is full", "并发", "排队", "请求过多",
        ]
        return phrases.contains { text.contains($0) }
    }

    /// Errors that should be retried with countdown on the same provider.
    /// Includes both network errors and transient server-side errors (5xx),
    /// plus concurrency-cap refusals (they clear once in-flight requests
    /// finish). Auth failures (401/403) retry only when the message
    /// explicitly says concurrency.
    var isRetryable: Bool {
        switch self {
        case .networkError, .transientError:
            return true
        case .invalidAPIKey, .providerError, .unknown:
            return isConcurrencyLimited
        case .decodingError, .rateLimited, .cancelled:
            return false
        }
    }

    /// Errors that indicate the provider itself cannot serve this request
    /// (rate limit, invalid key, permanent provider-side rejection). These trigger
    /// an immediate fallback to the next model in a group, without retry countdown.
    ///
    /// Note: transientError and networkError are also fallbackable — after
    /// auto-retry is exhausted on the current model, group fallback kicks in.
    var fallbackReason: String {
        switch self {
        case .rateLimited: return "Rate limited"
        case .invalidAPIKey: return "Invalid API key"
        case .providerError(let msg): return "Provider error: \(String(msg.prefix(60)))"
        default: return "Error"
        }
    }

    var isFallbackable: Bool {
        if isConcurrencyLimited { return false }
        switch self {
        case .rateLimited, .invalidAPIKey, .providerError:
            return true
        case .transientError, .networkError, .decodingError, .cancelled, .unknown:
            return false
        }
    }

    /// [T-fallback-503-budget] The HTTP status this error was mapped from, when
    /// the mapping site had one. nil for every non-HTTP condition.
    var httpStatusCode: Int? {
        if case .transientError(_, let code) = self { return code }
        return nil
    }

    /// A transient error the SERVER produced with a 5xx status — i.e. this
    /// model/deployment has no capacity right now, which another group member
    /// may well have. Distinct from a local/link transient (nil status), where
    /// switching models fixes nothing.
    var isServerCapacityTransient: Bool {
        guard let code = httpStatusCode else { return false }
        return (500...599).contains(code)
    }

    /// [FIX-261029-08] This error as the cause of a later one: a transient's
    /// own message without the "Service temporarily unavailable" prefix, a
    /// 429's cause if it already has one.
    var causeText: String {
        switch self {
        case .transientError(let message, _): return message
        case .rateLimited(let info): return info.cause ?? info.message
        default: return errorDescription ?? String(describing: self)
        }
    }

    /// [FIX-261029-08] A 429 that answered a re-send, with what made the
    /// re-send necessary. Any other error, or a 429 that already names a
    /// cause, is returned unchanged.
    func withRateLimitCause(_ prior: Error?) -> LLMError {
        guard case .rateLimited(var info) = self, info.cause == nil, let prior else { return self }
        if let llm = prior as? LLMError {
            if case .rateLimited(let priorInfo) = llm {
                guard let c = priorInfo.cause else { return self }
                info.cause = c
            } else {
                info.cause = llm.causeText
            }
        } else {
            info.cause = prior.localizedDescription
        }
        return .rateLimited(info)
    }

    var rateLimitInfo: RateLimitInfo? {
        if case .rateLimited(let info) = self { return info }
        return nil
    }
}

// BEGIN RateLimitInfo
/// [FIX-261029-08] What an HTTP 429 said, and what to do about it.
///
/// A 429 is the same status whether it comes from a cloud quota or from a
/// local inference server that refuses a second generation while it is
/// still releasing the one before (GH #503: a request cancelled after a
/// 120 s timeout was re-sent 70 ms later, got 429, was re-sent again as
/// its own "fallback" 1.6 s later, got 429 again, and the run ended with
/// "Rate limited - please try again later" - the timeout that started it
/// was gone from the message). So:
///   - the wait comes from the server's Retry-After when it sends one,
///     honoured up to `maxRetryAfterWait`; a longer Retry-After is not
///     waited out and not retried early either - the error surfaces (or a
///     group falls back) and the message says how long to wait;
///   - without a model group the same model is retried after that wait
///     (`retryDelay(attempt:)`); with a group the next member takes over
///     at once, as before;
///   - the message keeps the cause and a short, redacted summary of the body.
struct RateLimitInfo: Sendable, Equatable {
    /// Seconds from the Retry-After header (delta-seconds or an HTTP date).
    var retryAfterSeconds: Int? = nil
    /// The server's own words, summarized by `summarize(body:)`.
    var detail: String? = nil
    /// What made the request that got the 429 necessary (a timeout, say).
    var cause: String? = nil
    /// [FEAT-261104-08] A likely fix the server's words do not say (a GLM
    /// Coding Plan key on the pay-as-you-go endpoint). Shown after the status.
    var hint: String? = nil

    /// The longest server Retry-After that is waited out before retrying
    /// the same model. Beyond this the wait is the user's to make, not the
    /// run's: retrying earlier would only be refused again, and holding a
    /// run (and its background budget) for minutes on a quota window helps
    /// nobody. The error message names the wait instead.
    static let maxRetryAfterWait = 120

    /// [T-429-backoff] Same-model retries after a 429 before giving up.
    /// Relay endpoints cap pending requests per key, and the agent loop
    /// sends tool rounds back to back, so one retry was not enough.
    static let maxRateLimitRetries = 5
    /// Backoff when the server sends no Retry-After (seconds).
    static let rateLimitBackoff = [5, 10, 20, 40, 60]

    /// Wait before same-model retry `attempt` (1-based) after this 429:
    /// the server's Retry-After when it sends one, honoured exactly up to
    /// `maxRetryAfterWait`; otherwise the exponential ladder above.
    /// Nil when the server asked for longer than `maxRetryAfterWait`:
    /// do not retry this model now - surface the error (its message says
    /// how long to wait) or fall back to another group member.
    func retryDelay(attempt: Int) -> Int? {
        if let ra = retryAfterSeconds {
            return ra > Self.maxRetryAfterWait ? nil : max(1, ra)
        }
        let idx = min(max(attempt, 1), Self.rateLimitBackoff.count) - 1
        return Self.rateLimitBackoff[idx]
    }

    /// A Retry-After too long to wait out, in words ("about 45 min").
    static func waitDescription(seconds: Int) -> String {
        if seconds < 3600 { return "about \((seconds + 59) / 60) min" }
        return "about \((seconds + 3599) / 3600) h"
    }

    var message: String {
        var status = "HTTP 429"
        if let ra = retryAfterSeconds {
            status += ra > Self.maxRetryAfterWait
                ? ", retry after \(Self.waitDescription(seconds: ra)) — too long to wait automatically, so this was not retried; try again after that"
                : ", retry after \(ra) s"
        }
        if let detail { status += ": \(detail)" }
        if let cause {
            // A cause that ends a sentence would read "answering.; the retry".
            let trimmed = cause.trimmingCharacters(in: CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: ".。")))
            return "\(trimmed); the retry was rate limited (\(status))" + (hint.map { " \($0)" } ?? "")
        }
        return "Rate limited — please try again later (\(status))" + (hint.map { " \($0)" } ?? "")
    }

    /// The info for a 429 `response` with `body`.
    static func from(response: URLResponse?, body: String) -> RateLimitInfo {
        let retryAfter = (response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Retry-After")
        return RateLimitInfo(retryAfterSeconds: parseRetryAfter(retryAfter), detail: summarize(body: body),
                             hint: zhipuCodingPlanHint(url: response?.url, body: body))
    }

    /// [FEAT-261104-08] Zhipu (open.bigmodel.cn / api.z.ai) answers a GLM
    /// Coding Plan key used on the pay-as-you-go endpoint with HTTP 429 and
    /// error code 1113, "insufficient balance" - which reads like an empty
    /// wallet, not a wrong endpoint. Say what to try. Only on the
    /// pay-as-you-go path: on the Coding Plan path the same code means the
    /// plan itself has run out. No retry is made either way.
    static func zhipuCodingPlanHint(url: URL?, body: String) -> String? {
        guard let url, let host = url.host?.lowercased(),
              host == "open.bigmodel.cn" || host == "api.z.ai",
              !url.path.lowercased().contains("/coding/") else { return nil }
        guard let data = body.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let err = json["error"] as? [String: Any] else { return nil }
        let code = (err["code"] as? String) ?? (err["code"] as? Int).map(String.init)
        guard code == "1113" else { return nil }
        return AppLocalized("This may be a GLM Coding Plan key, which works only on the Coding Plan endpoint: edit the provider's base URL to …/api/coding/paas/v4, or add it again from the Zhipu template with the Coding Plan option.", comment: "Zhipu 429 code 1113 hint")
    }

    /// Ceiling for a parsed Retry-After (7 days). A server can send any
    /// digits it likes ("1e30" included); the value only ever feeds a
    /// comparison against `maxRetryAfterWait` and the message, so clamping
    /// loses nothing and keeps the Double -> Int conversion trap-free.
    static let maxParsedRetryAfterSeconds = 7 * 24 * 3600

    /// Seconds from a Double, clamped to `0...maxParsedRetryAfterSeconds`.
    /// `Int(_:)` traps on overflow, so the clamp happens in Double first.
    static func clampedRetryAfterSeconds(_ value: Double) -> Int {
        guard value.isFinite else { return maxParsedRetryAfterSeconds }
        if value <= 0 { return 0 }
        return Int(min(value.rounded(.up), Double(maxParsedRetryAfterSeconds)))
    }

    /// Retry-After as seconds from `now`: "120", or an HTTP date
    /// ("Wed, 21 Oct 2026 07:28:00 GMT"). nil when absent or unreadable;
    /// a date in the past is 0; anything huge clamps to
    /// `maxParsedRetryAfterSeconds`.
    static func parseRetryAfter(_ value: String?, now: Date = Date()) -> Int? {
        guard let raw = value?.trimmingCharacters(in: .whitespacesAndNewlines), !raw.isEmpty else { return nil }
        if let secs = Int(raw) { return min(max(0, secs), maxParsedRetryAfterSeconds) }
        if let secs = Double(raw), !secs.isNaN { return clampedRetryAfterSeconds(secs) }
        let fmt = DateFormatter()
        fmt.locale = Locale(identifier: "en_US_POSIX")
        fmt.timeZone = TimeZone(identifier: "GMT")
        for pattern in ["EEE, dd MMM yyyy HH:mm:ss zzz", "EEEE, dd-MMM-yy HH:mm:ss zzz", "EEE MMM d HH:mm:ss yyyy"] {
            fmt.dateFormat = pattern
            if let date = fmt.date(from: raw) {
                return clampedRetryAfterSeconds(date.timeIntervalSince(now))
            }
        }
        return nil
    }

    /// A one-line summary of a 429 body for the error message: the JSON
    /// `error.message` (or `error` / `message` string) when there is one,
    /// else the text; credentials-looking runs redacted, whitespace
    /// collapsed, at most `limit` characters. nil for an empty body.
    static func summarize(body: String, limit: Int = 200) -> String? {
        var text = body
        if let data = body.data(using: .utf8),
           let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            if let err = json["error"] as? [String: Any], let m = err["message"] as? String {
                text = m
            } else if let m = json["error"] as? String {
                text = m
            } else if let m = json["message"] as? String {
                text = m
            }
        }
        text = redact(text)
        text = text.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
        guard !text.isEmpty else { return nil }
        if text.count > limit { text = String(text.prefix(limit)) + "…" }
        return text
    }

    /// Bearer tokens, API keys (sk-…, key-…, AIza…) and long opaque
    /// key=value secrets become "[redacted]".
    static func redact(_ text: String) -> String {
        let patterns = [
            #"(?i)bearer\s+[A-Za-z0-9._~+/=-]+"#,
            #"\b(sk|pk|rk|key|sess)-[A-Za-z0-9_-]{8,}"#,
            #"\bAIza[0-9A-Za-z_-]{20,}"#,
            #"(?i)(api[_-]?key|access[_-]?token|secret|password)(["']?\s*[:=]\s*["']?)[^\s"',&}]+"#,
        ]
        var out = text
        for (i, p) in patterns.enumerated() {
            guard let re = try? NSRegularExpression(pattern: p) else { continue }
            let range = NSRange(out.startIndex..., in: out)
            let template = i == 3 ? "$1$2[redacted]" : "[redacted]"
            out = re.stringByReplacingMatches(in: out, range: range, withTemplate: template)
        }
        return out
    }
}
// END RateLimitInfo

// BEGIN MaxTokensDowngrade
/// A provider refusing the request because `max_tokens` (or its
/// `max_completion_tokens` / `max_output_tokens` spellings) is over what the
/// model accepts: HTTP 400 naming the field and saying it is invalid / too
/// large / over a stated limit. The defaults now ask for 128K, so this is
/// the safety net that makes asking big safe: the caller steps the value
/// down (the limit the message states when it states one, else half) and
/// re-sends on the same model, at most `maxSteps` times, instead of
/// failing or falling back. Pure text logic, mirrored by Android
/// `MaxTokensDowngrade` (LLMError.kt); the 429 ladder is a different error
/// family (`rateLimited`) and never reaches here.
enum MaxTokensDowngrade {
    /// Step-downs allowed per model before the error surfaces as before.
    static let maxSteps = 4
    /// Never step below this: a smaller budget cannot hold a useful reply,
    /// and a rejection at this size is about something else.
    static let minTokens = 256

    private static let fieldNames = [
        "max_tokens", "max_completion_tokens", "max_output_tokens",
        "maxoutputtokens", "max output tokens", "max tokens",
    ]
    private static let rejectionPhrases = [
        "invalid", "too large", "too big", "too high", "exceed", "at most",
        "greater than", "maximum allowed", "must be less",
        "less than or equal", "out of range", "valid range", "range of",
    ]

    /// Whether `message` is this rejection. A known HTTP status other than
    /// 400 rules it out; so does an explicit status marker in the text
    /// (`[401]`, `HTTP 403`, `error 404`) — providers that lose the status
    /// (Anthropic's detail-only message) still match on the wording.
    static func isRejection(message: String, statusCode: Int? = nil) -> Bool {
        if let statusCode, statusCode != 400 { return false }
        let text = message.lowercased()
        // "Unsupported parameter: 'max_tokens' is not supported ... Use
        // 'max_completion_tokens' instead" is about the parameter NAME;
        // sending a smaller number under the same name changes nothing.
        if text.contains("not supported"), text.contains("instead") { return false }
        if let marked = markedStatus(in: text), marked != 400 { return false }
        guard fieldNames.contains(where: { text.contains($0) }) else { return false }
        return rejectionPhrases.contains(where: { text.contains($0) })
    }

    /// The next value to send after this rejection, or nil when the message
    /// is not one / `current` is already at the floor. The limit stated in
    /// the message wins when it is usable (below `current`, at or above
    /// the floor); otherwise half of `current`.
    static func nextTokens(message: String, current: Int, statusCode: Int? = nil) -> Int? {
        guard current > minTokens, isRejection(message: message, statusCode: statusCode) else { return nil }
        if let stated = statedLimit(message: message, current: current) { return stated }
        let halved = max(minTokens, current / 2)
        return halved < current ? halved : nil
    }

    /// The output limit the message states ("at most 16384", "<= 8192",
    /// "128000 > 64000", "valid range [1, 8192]"), when one is stated and
    /// usable. The largest candidate below `current` wins: anchored
    /// patterns only, so a stray number elsewhere in the prose (a context
    /// window, a request id) is not mistaken for the limit.
    static func statedLimit(message: String, current: Int) -> Int? {
        let text = cleanNumbers(message.lowercased())
        let patterns = [
            #"at most (\d+)"#,
            #"no more than (\d+)"#,
            #"less than or equal to (\d+)"#,
            #"(?:<=|≤)\s*(\d+)"#,
            #"(?:maximum|max|limit)(?: allowed)?(?: value| number of output tokens)? (?:is|of|:|=) (\d+)"#,
            #"up to (\d+) (?:output |completion )?tokens"#,
            #"\d+ > (\d+)"#,
            #"\[\s*\d+\s*,\s*(\d+)\s*\]"#,
        ]
        var best: Int? = nil
        for pattern in patterns {
            guard let re = try? NSRegularExpression(pattern: pattern) else { continue }
            let range = NSRange(text.startIndex..., in: text)
            for match in re.matches(in: text, range: range) {
                guard match.numberOfRanges > 1,
                      let r = Range(match.range(at: 1), in: text),
                      let n = Int(text[r]), n >= minTokens, n < current else { continue }
                if best == nil || n > best! { best = n }
            }
        }
        return best
    }

    /// An explicit HTTP status the message itself carries, anchored to a
    /// marker (`[400]`, `http 400`, `error 400`, `status code: 400`) so a
    /// bare number in prose never counts.
    private static func markedStatus(in text: String) -> Int? {
        let pattern = #"(?:\[|http |error |status(?: code)?:? )([1-5]\d\d)\b"#
        guard let re = try? NSRegularExpression(pattern: pattern),
              let match = re.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)),
              match.numberOfRanges > 1,
              let r = Range(match.range(at: 1), in: text) else { return nil }
        return Int(text[r])
    }

    /// "16,384" -> "16384", so the number patterns read grouped digits.
    private static func cleanNumbers(_ text: String) -> String {
        guard let re = try? NSRegularExpression(pattern: #"(?<=\d),(?=\d{3}\b)"#) else { return text }
        return re.stringByReplacingMatches(
            in: text, range: NSRange(text.startIndex..., in: text), withTemplate: "")
    }
}
// END MaxTokensDowngrade
