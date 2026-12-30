package app.fwchat.data.net

import app.fwchat.domain.WebException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ExaWebToolsTest {
    private val server = MockWebServer()
    private lateinit var web: ExaWebTools

    @Before
    fun setUp() {
        server.start()
        web = ExaWebTools(OkHttpClient(), server.url("/mcp").toString(), retryDelayMs = 1)
    }

    @After fun tearDown() = server.close()

    private fun text(t: String, error: Boolean = false) =
        """{"result":{"content":[{"type":"text","text":${kotlinx.serialization.json.JsonPrimitive(t)}}]${if (error) ",\"isError\":true" else ""}},"jsonrpc":"2.0","id":1}"""
    private fun sse(json: String) = MockResponse(200, okhttp3.Headers.headersOf("Content-Type", "text/event-stream"), "event: message\ndata: $json\n\n")

    private val results = "Title: Page A\nURL: https://a.fr/1\nPublished: N/A\nAuthor: N/A\nHighlights:\nbla\n\n---\n\nTitle: Page B\nURL: https://b.fr/2\nPublished: 2026-06-03\nAuthor: X\nHighlights:\nble"

    @Test
    fun searchParsesTheResultsAndSendsOnlyTheQuery() = runBlocking {
        server.enqueue(sse(text(results)))
        val found = web.search("phare de Kerval")
        assertEquals(listOf("Page A" to "https://a.fr/1", "Page B" to "https://b.fr/2"), found.map { it.source.title to it.source.url })
        assertEquals("Highlights:\nbla", found[0].text)
        assertTrue(found[1].text.startsWith("Published: 2026-06-03"))
        val request = server.takeRequest()
        assertEquals(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"web_search_exa","arguments":{"query":"phare de Kerval","objective":"phare de Kerval","numResults":6}}}""",
            request.body!!.utf8(),
        )
        assertEquals("application/json, text/event-stream", request.headers["Accept"])
        assertEquals(null, request.headers["Authorization"])
    }

    @Test
    fun readAcceptsPlainJsonAndReportsFailures() = runBlocking {
        server.enqueue(MockResponse(body = text("# Titre\nURL: https://a.fr\n\nCorps")))
        assertTrue("Corps" in web.read("https://a.fr", 500))
        assertTrue("\"maxCharacters\":500" in server.takeRequest().body!!.utf8())
        for (response in listOf(sse(text("CRAWL_NETWORK_ERROR", error = true)), MockResponse(500), MockResponse(body = "<html>"), MockResponse(body = "{\"error\":{\"message\":\"non\"}}"))) {
            server.enqueue(response)
            try {
                web.read("https://a.fr", 500)
                fail()
            } catch (e: WebException) {
                assertFalse(e.message.isNullOrBlank())
            }
        }
    }

    @Test
    fun aBurstLimitIsRetriedOnceThenSaid() = runBlocking {
        server.enqueue(MockResponse(429))
        server.enqueue(sse(text(results)))
        assertEquals(2, web.search("x").size)
        repeat(2) { server.enqueue(MockResponse(429)) }
        try {
            web.search("x")
            fail()
        } catch (e: WebException) {
            assertTrue("saturée" in e.message!!)
        }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun callsGoOneAtATime() = runBlocking {
        repeat(4) { server.enqueue(sse(text(results)).newBuilder().headersDelay(50, java.util.concurrent.TimeUnit.MILLISECONDS).build()) }
        val start = System.nanoTime()
        List(4) { async { web.search("q$it") } }.awaitAll()
        assertTrue((System.nanoTime() - start) / 1_000_000 >= 200)
    }
}
