package com.openminis.app.provider.openai

import com.openminis.app.data.model.LLMModel
import java.util.concurrent.ConcurrentHashMap

/**
 * [FIX-261114-46] Which OpenAI wire API a model is reached through, for a
 * provider whose models do not all share one (GitHub Copilot, OpenMinis#574).
 *
 * Copilot serves Chat Completions and the Responses API from the same base
 * URL, and each model accepts only some of them: its `GET /models` answer
 * lists them per model as `supported_endpoints`. The OpenAI and xAI models
 * list `/responses` alone, so a request sent to `/chat/completions` - what
 * this app did for every Copilot model - is refused with HTTP 400
 * `unsupported_api_for_model`.
 *
 * The choice, in order:
 *  1. what the endpoint itself said for this model earlier in this process
 *     ([Memory], filled from a refusal - see [refusedApi]);
 *  2. the model's `supported_endpoints`: `/responses` when it is listed;
 *  3. Chat Completions - what was sent before, for a model saved before the
 *     list was read or for a `/models` answer without the field.
 *
 * Pure, so the whole decision is tested on the JVM.
 */
internal object EndpointRouting {

    const val RESPONSES = "/responses"
    const val CHAT_COMPLETIONS = "/chat/completions"

    /** `supported_endpoints` entries compare by their last path segments, any case. */
    private fun lists(endpoints: List<String>?, path: String): Boolean =
        endpoints.orEmpty().any { it.trim().trimEnd('/').lowercase().endsWith(path) }

    /**
     * True when the request for [model] goes to the Responses API.
     *
     * [honorListedResponses] is the Copilot rule: its list names the APIs a
     * model accepts and a listed `/responses` wins even when Chat
     * Completions is listed too. For every other provider the list is only
     * trusted when it is unambiguous - `/responses` listed and
     * `/chat/completions` not - so a relay that advertises both keeps the
     * Chat Completions route it had before. What the endpoint itself said
     * ([learned]) always wins.
     */
    fun usesResponses(model: LLMModel, learned: Boolean?, honorListedResponses: Boolean = true): Boolean {
        if (learned != null) return learned
        if (!lists(model.supportedEndpoints, RESPONSES)) return false
        return honorListedResponses || !lists(model.supportedEndpoints, CHAT_COMPLETIONS)
    }

    /**
     * The endpoint refused the model for the API the request used: true when
     * the other API should be tried. Only a refusal that names the API
     * mismatch counts - any other error (a bad parameter, a context
     * overflow, a plain 404 for a mistyped address or model) would be
     * refused by the other API too, and re-sending it there would turn one
     * clear error into two.
     *
     * Copilot's body (HTTP 400): `{"error":{"message":"model \"gpt-5.5\" is
     * not accessible via the /chat/completions endpoint","code":
     * "unsupported_api_for_model"}}`.
     *
     * A Responses-only relay (Jarvis and kin) refuses Chat Completions with
     * HTTP 404 instead, code `unsupported_endpoint` and a message saying it
     * only supports the Responses API (`wire_api = "responses"`). That
     * wording is explicit enough to switch on at 400 or 404; the generic
     * Copilot phrasing stays 400-only, so an ordinary 404 never flips the
     * route. The mirror image (a Chat-Completions-only relay refusing
     * `/responses`) switches back the same way. Direction matters: a
     * "Responses only" body is never a reason to leave the Responses API.
     */
    fun refusedApi(status: Int, body: String, sentToResponses: Boolean): Boolean {
        if (status != 400 && status != 404) return false
        val text = body.lowercase()

        val responsesOnly = text.contains("only supports the responses") ||
            text.contains("only support the responses") ||
            text.contains("only supported in the responses api") ||
            text.contains("only supported via the responses api") ||
            text.contains("only accessible via the /responses endpoint") ||
            text.contains("只支持 responses") || text.contains("只支持responses") ||
            text.contains("不支持 chat completions") || text.contains("不支持chat completions") ||
            text.contains("does not support chat completions") ||
            text.contains("doesn't support chat completions") ||
            text.contains("chat completions is not supported") ||
            text.contains("chat completions are not supported") ||
            Regex("""wire_api[^a-z]{0,6}responses""").containsMatchIn(text)
        val chatOnly = text.contains("only supports chat completions") ||
            text.contains("only support chat completions") ||
            text.contains("only supports the chat completions") ||
            text.contains("only supported in the chat completions api") ||
            text.contains("only supported via the chat completions api") ||
            text.contains("only accessible via the /chat/completions endpoint") ||
            text.contains("只支持 chat completions") || text.contains("只支持chat completions") ||
            text.contains("不支持 responses") || text.contains("不支持responses") ||
            text.contains("does not support responses") ||
            text.contains("doesn't support responses") ||
            text.contains("responses is not supported") ||
            text.contains("responses are not supported") ||
            Regex("""wire_api[^a-z]{0,6}chat""").containsMatchIn(text)

        if (!sentToResponses) {
            if (responsesOnly) return true
            // The code alone is not enough: it must point at Responses, and
            // not be contradicted by a Chat-Completions-only message.
            if (text.contains("unsupported_endpoint") && text.contains("responses") && !chatOnly) return true
        } else {
            if (chatOnly && !responsesOnly) return true
            if (text.contains("unsupported_endpoint") && text.contains("chat completions") && !responsesOnly) return true
        }

        if (status != 400) return false
        if (text.contains("unsupported_api_for_model")) return true
        val used = if (sentToResponses) RESPONSES else CHAT_COMPLETIONS
        if (text.contains("not accessible via the $used endpoint")) return true
        if (text.contains("not supported via the $used endpoint")) return true
        return false
    }

    /**
     * What a refusal taught, per endpoint and model, for the life of the
     * process. Not persisted: the next model-list refresh carries the real
     * `supported_endpoints`, and a stale lesson must not outlive it for long.
     */
    object Memory {
        private val learned = ConcurrentHashMap<String, Boolean>()

        /**
         * Per provider instance AND endpoint AND model: two instances on
         * the same base URL (different accounts/keys) do not share a
         * lesson, and neither do two relays serving the same model id.
         * [instanceId] is null only for providers built outside
         * ProviderFactory (tests, one-off calls).
         */
        fun key(basePath: String, modelId: String, instanceId: String? = null): String =
            "${instanceId.orEmpty()}|${basePath.trimEnd('/')}|$modelId"

        fun get(key: String): Boolean? = learned[key]

        fun record(key: String, usesResponses: Boolean) {
            learned[key] = usesResponses
        }

        /** Both APIs refused the model: neither lesson is worth keeping. */
        fun forget(key: String) {
            learned.remove(key)
        }

        internal fun resetForTest() = learned.clear()
    }
}

/**
 * [FIX-261114-46] The request was refused because the model is not served
 * through the API it was sent to; the caller re-sends it once through the
 * other one. Thrown before anything was emitted.
 */
internal class EndpointMismatchRetry(val original: com.openminis.app.data.model.LLMError) :
    Exception(original.message, original)
