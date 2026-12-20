package com.openminis.app.provider

import com.openminis.app.data.model.LLMMessage
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.LLMStreamChunk
import com.openminis.app.data.model.ThinkingLevel
import com.openminis.app.provider.openai.EndpointRouting
import com.openminis.app.provider.openai.OpenAIProvider
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A Responses-only relay (Jarvis and kin) filled in as an ordinary OpenAI
 * instance: `/chat/completions` is refused with HTTP 404
 * `unsupported_endpoint` and a message saying only the Responses API is
 * supported. The request must be re-sent through `/responses` once, and
 * go there directly afterwards. The mirror image (Chat-Completions-only)
 * switches back. A plain 404 never flips the route.
 *
 * Offline, against a local mock server; no real account or key.
 */
@RunWith(RobolectricTestRunner::class)
class JarvisEndpointRoutingTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        EndpointRouting.Memory.resetForTest()
    }

    @After
    fun tearDown() {
        server.shutdown()
        EndpointRouting.Memory.resetForTest()
    }

    private val jarvisRefusal =
        """{"error":{"message":"本站只支持 Responses 接口（Codex CLI / Codex Desktop），不支持 Chat Completions。请在 ~/.codex/config.toml 的 provider 里设置 base_url = \"https://jarvisai.to/v1\"、wire_api = \"responses\"。This service only supports the Responses API (wire_api = \"responses\").","type":"invalid_request_error","code":"unsupported_endpoint"}}"""

    private val chatOnlyRefusal =
        """{"error":{"message":"This service only supports Chat Completions (wire_api = \"chat\"); the Responses API is not supported.","type":"invalid_request_error","code":"unsupported_endpoint"}}"""

    private val responsesSse = """
        data: {"type":"response.output_text.delta","delta":"hello from responses"}

        data: {"type":"response.completed","response":{"status":"completed"}}

    """.trimIndent() + "\n"

    private val chatSse = """
        data: {"choices":[{"index":0,"delta":{"role":"assistant","content":"hello from chat"}}]}

        data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

        data: [DONE]

    """.trimIndent() + "\n"

    private fun sse(body: String) = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body)
    private fun refusal(body: String) = MockResponse().setResponseCode(404).setBody(body)

    private fun model(id: String) = LLMModel(
        id = id,
        displayName = id,
        provider = "OpenAI",
        supportsReasoning = true,
        inputModalities = listOf("text"),
    )

    /** An ordinary API-key OpenAI instance pointed at the mock server. */
    private fun plainOpenAI(id: String, useResponsesAPI: Boolean = false) = OpenAIProvider(
        apiKey = "test-key",
        model = model(id),
        basePath = server.url("/v1").toString().trimEnd('/'),
        useResponsesAPI = useResponsesAPI,
    )

    private fun send(provider: OpenAIProvider): List<LLMStreamChunk> = runBlocking {
        provider.streamMessageClamped(
            messages = listOf(LLMMessage(LLMMessage.Role.USER, "hi")),
            systemPrompt = "You are a test.",
            maxTokens = 2048,
            temperature = null,
            imageParts = emptyList(),
            tools = emptyList(),
            thinkingLevel = ThinkingLevel.OFF,
        ).toList()
    }

    private fun text(chunks: List<LLMStreamChunk>) =
        chunks.filterIsInstance<LLMStreamChunk.Text>().joinToString("") { it.text }

    // ── The refusal wording ─────────────────────────────────────────────

    @Test
    fun `jarvis refusal on chat completions counts, and only in that direction`() {
        assertTrue(EndpointRouting.refusedApi(404, jarvisRefusal, sentToResponses = false))
        assertTrue(EndpointRouting.refusedApi(400, jarvisRefusal, sentToResponses = false))
        assertFalse("never a reason to leave the Responses API",
            EndpointRouting.refusedApi(404, jarvisRefusal, sentToResponses = true))
        assertFalse(EndpointRouting.refusedApi(500, jarvisRefusal, sentToResponses = false))
    }

    @Test
    fun `chat-completions-only refusal on responses counts, and only in that direction`() {
        assertTrue(EndpointRouting.refusedApi(404, chatOnlyRefusal, sentToResponses = true))
        assertFalse(EndpointRouting.refusedApi(404, chatOnlyRefusal, sentToResponses = false))
    }

    @Test
    fun `an ordinary 404 never flips the route`() {
        assertFalse(EndpointRouting.refusedApi(404,
            """{"error":{"message":"model gpt-6-astra does not exist","code":"model_not_found"}}""", false))
        assertFalse(EndpointRouting.refusedApi(404,
            """{"error":{"message":"404 page not found"}}""", false))
        assertFalse("the code alone, pointing nowhere, is not enough",
            EndpointRouting.refusedApi(404,
                """{"error":{"message":"unsupported endpoint","code":"unsupported_endpoint"}}""", false))
        // The generic Copilot phrasing stays 400-only.
        assertFalse(EndpointRouting.refusedApi(404,
            """{"error":{"message":"model \"gpt-5.5\" is not accessible via the /chat/completions endpoint","code":"unsupported_api_for_model"}}""",
            false))
    }

    // ── On the wire ─────────────────────────────────────────────────────

    @Test
    fun `plain openai instance is re-sent to responses once, then goes there directly`() {
        server.enqueue(refusal(jarvisRefusal))
        server.enqueue(sse(responsesSse))
        server.enqueue(sse(responsesSse))

        assertEquals("hello from responses", text(send(plainOpenAI("gpt-6-astra"))))
        assertEquals("/v1/chat/completions", server.takeRequest().path)
        val retried = server.takeRequest()
        assertEquals("/v1/responses", retried.path)
        val b = JSONObject(retried.body.readUtf8())
        assertTrue("the retry is a Responses body", b.has("input"))
        assertTrue("Jarvis requires streaming", b.getBoolean("stream"))
        assertFalse(b.has("messages"))

        // A new provider object for the same endpoint + model does not
        // pay the refusal again.
        assertEquals("hello from responses", text(send(plainOpenAI("gpt-6-astra"))))
        assertEquals("/v1/responses", server.takeRequest().path)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `responses instance refused as chat-only falls back to chat completions once`() {
        server.enqueue(refusal(chatOnlyRefusal))
        server.enqueue(sse(chatSse))
        assertEquals("hello from chat", text(send(plainOpenAI("gpt-6-astra", useResponsesAPI = true))))
        assertEquals("/v1/responses", server.takeRequest().path)
        assertEquals("/v1/chat/completions", server.takeRequest().path)
        assertEquals(2, server.requestCount)
    }
}
