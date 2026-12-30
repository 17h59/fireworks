package app.fwchat.data.net

import app.fwchat.domain.ApiMessage
import app.fwchat.domain.ChatRequest
import app.fwchat.domain.GenParams
import app.fwchat.domain.StreamEvent
import app.fwchat.domain.ToolCall
import app.fwchat.domain.ToolSpec
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Appels d'outils dans le flux et dans le corps des requetes. */
class ToolStreamingTest {
    private val request = ChatRequest("nanogpt:m", listOf(ApiMessage("user", "x")), GenParams())

    private fun stream(vararg data: String): List<StreamEvent> = MockWebServer().use { server ->
        server.start()
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(data.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n"))
        runBlocking { NanoGptApiImpl(OkHttpClient(), server.url("/api").toString()).streamChat("K", request).toList() }
    }

    private fun delta(json: String, end: String = "") = """{"choices":[{"index":0,"delta":$json${if (end.isEmpty()) "" else ",\"finish_reason\":\"$end\""}}]}"""

    @Test
    fun fragmentsAreAssembledByIndex() {
        val events = stream(
            delta("""{"role":"assistant","content":""}"""),
            """{"x_nanogpt_tool_progress":{"a":1}}""",
            delta("""{"tool_calls":[{"index":0,"id":"a","type":"function","function":{"name":"web_search","arguments":""}}]}"""),
            delta("""{"tool_calls":[{"index":0,"function":{"arguments":"{\"query\":"}},{"index":1,"id":"b","function":{"name":"read_page","arguments":"{\"url\":\"u\"}"}}]}"""),
            delta("""{"tool_calls":[{"index":0,"function":{"arguments":"\"été\"}"}}]}"""),
            """{"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}],"usage":{"prompt_tokens":5,"completion_tokens":2}}""",
        )
        val calls = events.filterIsInstance<StreamEvent.ToolCalls>().single().calls
        assertEquals(listOf(ToolCall("a", "web_search", """{"query":"été"}"""), ToolCall("b", "read_page", """{"url":"u"}""")), calls)
        assertEquals(StreamEvent.Finish("tool_calls"), events.last())
        assertTrue(events.contains(StreamEvent.Usage(5, 2, null)))
    }

    @Test
    fun missingIndexAndIdAreTolerated() {
        val calls = stream(
            delta("""{"tool_calls":[{"id":"a","function":{"name":"web_search","arguments":"{\"q"}}]}"""),
            delta("""{"tool_calls":[{"function":{"arguments":"uery\":\"x\"}"}}]}"""),
            delta("""{"tool_calls":[{"id":"b","function":{"name":"read_page","arguments":{"url":"u"}}}]}""", "tool_calls"),
        ).filterIsInstance<StreamEvent.ToolCalls>().single().calls
        assertEquals(listOf("""{"query":"x"}""", """{"url":"u"}"""), calls.map { it.arguments })
        val noId = stream(delta("""{"tool_calls":[{"index":0,"function":{"name":"web_search","arguments":"{}"}}]}""", "stop"))
        assertEquals("call_0", noId.filterIsInstance<StreamEvent.ToolCalls>().single().calls.single().id)
    }

    @Test
    fun bodiesCarryToolsOnlyWhenAsked() {
        val withTools = request.copy(
            messages = listOf(
                ApiMessage("user", "x"),
                ApiMessage("assistant", "", toolCalls = listOf(ToolCall("a", "web_search", """{"query":"q"}"""))),
                ApiMessage("tool", "R", toolCallId = "a"),
            ),
            tools = listOf(ToolSpec("web_search", "D", """{"type":"object"}""")),
        )
        val expected = """"messages":[{"role":"user","content":"x"},{"role":"assistant","content":"","tool_calls":[{"id":"a","type":"function","function":{"name":"web_search","arguments":"{\"query\":\"q\"}"}}]},{"role":"tool","content":"R","tool_call_id":"a"}]"""
        for (body in listOf(NanoGptApiImpl.buildChatBody(withTools), FireworksApiImpl.buildChatBody(withTools), FeatherlessApiImpl.buildChatBody(withTools))) {
            assertTrue(body, expected in body)
            assertTrue(body, body.endsWith(""""tools":[{"type":"function","function":{"name":"web_search","description":"D","parameters":{"type":"object"}}}]}"""))
        }
        assertEquals(
            """{"model":"m","messages":[{"role":"user","content":"x"}],"stream":true,"stream_options":{"include_usage":true}}""",
            NanoGptApiImpl.buildChatBody(request),
        )
    }
}
